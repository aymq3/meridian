package com.meridian.watch.notifications

import com.meridian.watch.data.db.AppNotificationRule

/** [status] is one of the `STATUS_*` constants; [reason] is a short explanation for the log screen. */
data class RuleDecision(
    val allowed: Boolean,
    val status: String,
    val reason: String,
) {
    companion object {
        const val STATUS_ALLOWED = "ALLOWED"
        const val STATUS_APP_DISABLED = "APP_DISABLED"
        const val STATUS_SCREEN_ON = "SCREEN_ON"
        const val STATUS_QUIET_HOURS = "QUIET_HOURS"
        const val STATUS_COOLDOWN = "COOLDOWN"
        const val STATUS_MUTED_KEYWORD = "MUTED_KEYWORD"
        const val STATUS_NO_ALLOWED_KEYWORD = "NO_ALLOWED_KEYWORD"
    }
}

/** Decides whether a phone notification is forwarded to the watch. Holds no state. */
object NotificationRuleEngine {

    /**
     * Checks run in a fixed order and the first match blocks: app disabled, screen on, quiet hours,
     * cooldown, mute keywords, allow keywords. A mute keyword therefore beats an allow keyword.
     *
     * @param currentMinuteOfDay local time as minutes since midnight, 0..1439
     * @param lastSentTimestampMs when this app last had a notification forwarded, or 0 if never
     */
    fun evaluate(
        rule: AppNotificationRule,
        title: String?,
        text: String?,
        isScreenOn: Boolean,
        currentMinuteOfDay: Int,
        lastSentTimestampMs: Long,
        nowMs: Long,
    ): RuleDecision {
        if (!rule.enabled) {
            return blocked(RuleDecision.STATUS_APP_DISABLED, "Notifications are off for this app")
        }
        if (rule.onlyWhenScreenOff && isScreenOn) {
            return blocked(RuleDecision.STATUS_SCREEN_ON, "Phone screen is on")
        }
        if (isInQuietHours(currentMinuteOfDay, rule.quietStartMinute, rule.quietEndMinute)) {
            return blocked(RuleDecision.STATUS_QUIET_HOURS, "Quiet hours are active")
        }

        val remainingMs = remainingCooldownMs(rule.minCooldownSeconds, lastSentTimestampMs, nowMs)
        if (remainingMs > 0) {
            val seconds = (remainingMs + 999) / 1000
            return blocked(RuleDecision.STATUS_COOLDOWN, "Cooldown active for another $seconds s")
        }

        val mutedBy = parseKeywords(rule.muteKeywordsCsv).firstOrNull { matches(it, title, text) }
        if (mutedBy != null) {
            return blocked(RuleDecision.STATUS_MUTED_KEYWORD, "Contains muted keyword \"$mutedBy\"")
        }

        val allowKeywords = parseKeywords(rule.allowKeywordsCsv)
        if (allowKeywords.isEmpty()) {
            return RuleDecision(true, RuleDecision.STATUS_ALLOWED, "Passed all rules")
        }
        val allowedBy = allowKeywords.firstOrNull { matches(it, title, text) }
            ?: return blocked(RuleDecision.STATUS_NO_ALLOWED_KEYWORD, "No allowed keyword found")
        return RuleDecision(true, RuleDecision.STATUS_ALLOWED, "Contains allowed keyword \"$allowedBy\"")
    }

    /** Start is inclusive and end exclusive. A start after the end wraps past midnight. */
    internal fun isInQuietHours(minuteOfDay: Int, startMinute: Int, endMinute: Int): Boolean = when {
        startMinute == endMinute -> false
        startMinute < endMinute -> minuteOfDay in startMinute until endMinute
        else -> minuteOfDay >= startMinute || minuteOfDay < endMinute
    }

    internal fun parseKeywords(csv: String): List<String> =
        csv.split(',').map(String::trim).filter(String::isNotEmpty)

    private fun remainingCooldownMs(cooldownSeconds: Int, lastSentMs: Long, nowMs: Long): Long {
        if (cooldownSeconds <= 0 || lastSentMs <= 0) return 0
        val elapsedMs = nowMs - lastSentMs
        // A negative value means the clock was set back; blocking then could last arbitrarily long.
        if (elapsedMs < 0) return 0
        return cooldownSeconds * 1000L - elapsedMs
    }

    private fun matches(keyword: String, title: String?, text: String?): Boolean =
        title.orEmpty().contains(keyword, ignoreCase = true) || text.orEmpty().contains(keyword, ignoreCase = true)

    private fun blocked(status: String, reason: String) = RuleDecision(false, status, reason)
}
