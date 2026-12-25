package com.meridian.watch.notifications

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import com.meridian.watch.ble.ConnectionStatus
import com.meridian.watch.ble.MeridianBleController
import com.meridian.watch.ble.SocialType
import com.meridian.watch.ble.WatchEvent
import com.meridian.watch.data.db.AppNotificationRule
import com.meridian.watch.data.db.MeridianDatabase
import com.meridian.watch.data.db.NotificationLogEntry
import com.meridian.watch.data.prefs.DndSyncMode
import com.meridian.watch.data.prefs.UserPreferences
import java.time.LocalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Forwards phone notifications to the watch according to the user's rules, and routes replies and
 * media commands from the watch back to the phone.
 */
class MeridianNotificationListener : NotificationListenerService() {

    private class ReplyTarget(
        val packageName: String,
        val appLabel: String,
        val intent: PendingIntent,
        val inputs: Array<RemoteInput>,
    )

    private data class Content(val title: String, val text: String)

    private lateinit var database: MeridianDatabase
    private lateinit var preferences: UserPreferences
    private lateinit var powerManager: PowerManager
    private lateinit var media: MediaSessionTracker

    /** Exists while Android keeps the listener connected. */
    private var scope: CoroutineScope? = null
    private val phoneDnd = MutableStateFlow(false)
    private val mediaChanged = Channel<Unit>(Channel.CONFLATED)
    private val replies = ReplyRouter<ReplyTarget>()

    // Used only by the single-threaded notification dispatcher.
    private val lastSentMs = mutableMapOf<String, Long>()
    private val lastPosted = mutableMapOf<String, Pair<Content, Long>>()
    private val forwardedCalls = mutableSetOf<String>()
    private val groupsWithChildren = mutableSetOf<String>()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val notificationDispatcher = Dispatchers.Default.limitedParallelism(1)

    override fun onCreate() {
        super.onCreate()
        MeridianBleController.initialize(this)
        database = MeridianDatabase.getInstance(this)
        preferences = UserPreferences(this)
        powerManager = getSystemService(PowerManager::class.java)
        media = MediaSessionTracker(this, ComponentName(this, javaClass)) { mediaChanged.trySend(Unit) }
    }

    override fun onListenerConnected() {
        disconnectScope()
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = newScope
        phoneDnd.value = isDnd(currentInterruptionFilter)
        media.start()
        newScope.launch { MeridianBleController.watchEvents.collect(::onWatchEvent) }
        newScope.launch { forwardMediaInfo() }
        newScope.launch {
            // A newly connected watch does not know the current track.
            MeridianBleController.connectionState.map { it.status }.distinctUntilChanged()
                .filter { it == ConnectionStatus.CONNECTED }
                .collect { mediaChanged.trySend(Unit) }
        }
        newScope.launch {
            // The protocol has no DND event from the watch, so TWO_WAY can only act like PHONE_TO_WATCH.
            combine(preferences.settings.map { it.dndSyncMode }, phoneDnd) { mode, active ->
                mode != DndSyncMode.OFF && active
            }.distinctUntilChanged().collect(MeridianBleController::setDndOnWatch)
        }
    }

    override fun onListenerDisconnected() {
        disconnectScope()
        // Android may unbind the listener on its own, for example after an app update. This does
        // nothing if the user has revoked notification access.
        requestRebind(ComponentName(this, javaClass))
    }

    override fun onDestroy() {
        disconnectScope()
        super.onDestroy()
    }

    private fun disconnectScope() {
        val oldScope = scope ?: return
        scope = null
        oldScope.cancel()
        media.stop()
        replies.clear()
    }

    override fun onInterruptionFilterChanged(interruptionFilter: Int) {
        phoneDnd.value = isDnd(interruptionFilter)
    }

    private fun isDnd(filter: Int) = filter == INTERRUPTION_FILTER_PRIORITY ||
        filter == INTERRUPTION_FILTER_ALARMS || filter == INTERRUPTION_FILTER_NONE

    // region Phone to watch

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap?) {
        // Read now, because the ranking may have changed by the time the coroutine runs.
        val ranking = Ranking()
        val passesDnd = rankingMap?.getRanking(sbn.key, ranking) == true && ranking.matchesInterruptionFilter()
        scope?.launch(notificationDispatcher) {
            guarded("handle a notification") { process(sbn, passesDnd) }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        replies.remove(sbn.key)
        scope?.launch(notificationDispatcher) {
            lastPosted.remove(sbn.key)
            if (forwardedCalls.remove(sbn.key)) {
                val content = sbn.notification.content()
                MeridianBleController.sendNotification(
                    watchId(sbn), sbn.packageName, content.title, content.text, type = SocialType.CALL_ENDED,
                )
            }
        }
    }

    private suspend fun process(sbn: StatusBarNotification, passesDnd: Boolean) {
        val notification = sbn.notification
        if (sbn.packageName == packageName) return
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) {
            if (sbn.isGroup) groupsWithChildren += sbn.groupKey
        } else {
            // A summary only repeats what its children said, but some apps post one without children.
            // Children may arrive just after it.
            delay(GROUP_SETTLE_MS)
            if (hasChildren(sbn)) return
        }
        val isCall = isIncomingCall(notification)
        val isBackground = sbn.isOngoing && !isCall
        val content = notification.content()
        // The time tells a second, identical message apart from a repost of the first.
        val posted = content to notification.`when`
        val previous = lastPosted.put(sbn.key, posted)
        // Apps repost unchanged notifications, and ongoing ones such as downloads change constantly.
        if (previous == posted || (isBackground && previous != null)) return
        val isEmpty = content.title.isBlank() && content.text.isBlank()
        if (isBackground && isEmpty) return

        val now = System.currentTimeMillis()
        val rule = database.appNotificationRuleDao().get(sbn.packageName) ?: createRule(sbn.packageName)
        if (isBackground) return log(now, rule, content, STATUS_BLOCKED, "Ongoing background notification")
        if (isEmpty) return log(now, rule, content, STATUS_BLOCKED, "Notification has no readable text")

        val settings = preferences.settings.first()
        if (isCall && !settings.callNotificationsEnabled) {
            return log(now, rule, content, STATUS_BLOCKED, "Call alerts are turned off")
        }
        if (!isCall && !settings.appNotificationsEnabled) {
            return log(now, rule, content, STATUS_BLOCKED, "App notifications are turned off")
        }

        val time = LocalTime.now()
        val decision = NotificationRuleEngine.evaluate(
            rule = rule,
            title = content.title,
            text = content.text,
            isScreenOn = powerManager.isInteractive,
            currentMinuteOfDay = time.hour * 60 + time.minute,
            lastSentTimestampMs = lastSentMs[sbn.packageName] ?: 0L,
            nowMs = now,
        )
        if (!decision.allowed) return log(now, rule, content, STATUS_BLOCKED, decision.reason)
        if (MeridianBleController.connectionState.value.isDndActive && !passesDnd) {
            return log(now, rule, content, STATUS_BLOCKED, "Do Not Disturb is on")
        }

        MeridianBleController.sendNotification(
            id = watchId(sbn),
            packageName = sbn.packageName,
            title = content.title.ifBlank { rule.appLabel },
            text = content.text,
            postedAtMs = sbn.postTime,
            type = if (isCall) SocialType.INCOMING_CALL else SocialType.forPackage(sbn.packageName),
        ).onSuccess {
            lastSentMs[sbn.packageName] = now
            if (isCall) forwardedCalls += sbn.key
            rememberReplyTarget(sbn, rule.appLabel, content)
            preferences.setLastNotificationSentMs(now)
            log(now, rule, content, STATUS_SENT, decision.reason)
        }.onFailure {
            log(now, rule, content, STATUS_FAILED, it.message ?: "Could not reach the watch")
        }
    }

    /** Also true if the children were dismissed since, so that a leftover summary is not sent as news. */
    private fun hasChildren(summary: StatusBarNotification): Boolean =
        summary.groupKey in groupsWithChildren || activeNotifications.orEmpty().any {
            it.groupKey == summary.groupKey && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
        }

    /** Saves a default rule so that the app shows up in the rules screen. */
    private suspend fun createRule(packageName: String): AppNotificationRule {
        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        }
        return AppNotificationRule(packageName = packageName, appLabel = label)
            .also { database.appNotificationRuleDao().upsert(it) }
    }

    private suspend fun log(
        timestampMs: Long,
        rule: AppNotificationRule,
        content: Content,
        status: String,
        reason: String,
    ) {
        // Also prunes old entries.
        database.notificationLogDao().insertAndPrune(
            NotificationLogEntry(
                timestampMs = timestampMs,
                packageName = rule.packageName,
                appLabel = rule.appLabel,
                title = content.title,
                preview = content.text.take(PREVIEW_LENGTH),
                status = status,
                reason = reason,
            ),
        )
    }

    private fun Notification.content(): Content {
        // Fields can be present but blank, so each falls through to the next one with real text.
        fun extra(key: String) = extras.getCharSequence(key).clean()
        val messaging by lazy(LazyThreadSafetyMode.NONE) {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(this)
        }
        val lastMessage by lazy(LazyThreadSafetyMode.NONE) {
            messaging?.messages?.lastOrNull { it.text.clean() != null }
        }
        val title = extra(Notification.EXTRA_TITLE)
            ?: extra(Notification.EXTRA_TITLE_BIG)
            ?: messaging?.conversationTitle.clean()
            ?: lastMessage?.person?.name.clean()
        val text = extra(Notification.EXTRA_BIG_TEXT)
            ?: extra(Notification.EXTRA_TEXT)
            ?: lastMessage?.text.clean()
            ?: extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.mapNotNull { it.clean() }?.joinToString("\n")?.ifEmpty { null }
            ?: tickerText.clean()?.takeIf { it != title }
        return Content(title.orEmpty(), text.orEmpty())
    }

    /** Trimmed plain text, or null if nothing is left. */
    private fun CharSequence?.clean(): String? = this?.toString()?.trim()?.ifEmpty { null }

    /** A call notification that rings has a full-screen intent; one for a call in progress does not. */
    private fun isIncomingCall(notification: Notification) =
        notification.category == Notification.CATEGORY_CALL && notification.fullScreenIntent != null

    private fun watchId(sbn: StatusBarNotification) = sbn.key.hashCode() and Int.MAX_VALUE

    // endregion
    // region Watch to phone

    private suspend fun onWatchEvent(event: WatchEvent) = guarded("handle a watch event") {
        when (event) {
            is WatchEvent.QuickReply -> sendReply(event)
            is WatchEvent.MediaControl -> withContext(Dispatchers.Main) { media.handle(event) }
            else -> Unit
        }
    }

    private fun rememberReplyTarget(sbn: StatusBarNotification, appLabel: String, content: Content) {
        val action = sbn.notification.actions.orEmpty().firstOrNull { action ->
            action.actionIntent != null && action.remoteInputs.orEmpty().any { it.allowFreeFormInput }
        }
        if (action == null) {
            replies.remove(sbn.key)
            return
        }
        val target = ReplyTarget(sbn.packageName, appLabel, action.actionIntent, action.remoteInputs)
        replies.add(ReplyCandidate(sbn.key, content.title, target))
    }

    private suspend fun sendReply(reply: WatchEvent.QuickReply) {
        val candidate = replies.find(reply.contact)
        if (candidate == null) {
            logReply(packageName, "Meridian", reply, STATUS_FAILED, "Could not tell which message this reply answers")
            return
        }
        val target = candidate.target
        val results = Bundle()
        target.inputs.filter { it.allowFreeFormInput }.forEach { results.putCharSequence(it.resultKey, reply.text) }
        val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(target.inputs, intent, results)
        try {
            target.intent.send(this, 0, intent)
            replies.remove(candidate.key)
            logReply(target.packageName, target.appLabel, reply, STATUS_SENT, "Reply to ${candidate.sender}")
        } catch (_: PendingIntent.CanceledException) {
            replies.remove(candidate.key)
            logReply(target.packageName, target.appLabel, reply, STATUS_FAILED, "The message can no longer be answered")
        }
    }

    private suspend fun logReply(
        packageName: String,
        appLabel: String,
        reply: WatchEvent.QuickReply,
        status: String,
        reason: String,
    ) = log(
        System.currentTimeMillis(),
        AppNotificationRule(packageName = packageName, appLabel = appLabel),
        Content("Reply from watch", reply.text),
        status,
        reason,
    )

    private suspend fun forwardMediaInfo() {
        for (change in mediaChanged) {
            // Players report several changes per track; send only the settled result.
            delay(MEDIA_SETTLE_MS)
            mediaChanged.tryReceive()
            val state = MeridianBleController.connectionState.value
            if (!state.isConnected || !state.capabilities.supportsMediaControl) continue
            guarded("send the current track") {
                MeridianBleController.setMusicInfo(withContext(Dispatchers.Main) { media.currentInfo() })
                    .onFailure { Log.i(TAG, "Track was not sent: ${it.message}") }
            }
        }
    }

    // endregion

    /** One bad notification or media app must not stop the listener. */
    private suspend fun guarded(action: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not $action", e)
        }
    }

    companion object {
        const val STATUS_SENT = "SENT"
        const val STATUS_BLOCKED = "BLOCKED"
        const val STATUS_FAILED = "FAILED"

        private const val TAG = "NotificationListener"
        private const val PREVIEW_LENGTH = 200
        private const val MEDIA_SETTLE_MS = 300L
        private const val GROUP_SETTLE_MS = 500L
    }
}
