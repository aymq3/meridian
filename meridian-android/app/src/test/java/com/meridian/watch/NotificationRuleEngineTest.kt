package com.meridian.watch

import com.meridian.watch.data.db.AppNotificationRule
import com.meridian.watch.notifications.NotificationRuleEngine
import com.meridian.watch.notifications.RuleDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationRuleEngineTest {
    private val rule = AppNotificationRule(packageName = "com.example.chat", appLabel = "Chat")
    private val now = 1_700_000_000_000L

    private fun evaluate(
        rule: AppNotificationRule = this.rule,
        title: String? = "Alice",
        text: String? = "Lunch at noon?",
        isScreenOn: Boolean = false,
        minute: Int = 12 * 60,
        lastSentMs: Long = 0L,
    ) = NotificationRuleEngine.evaluate(rule, title, text, isScreenOn, minute, lastSentMs, now)

    private fun assertAllowed(decision: RuleDecision) {
        assertTrue("Expected allowed but was $decision", decision.allowed)
        assertEquals(RuleDecision.STATUS_ALLOWED, decision.status)
        assertTrue(decision.reason.isNotBlank())
    }

    private fun assertBlocked(status: String, decision: RuleDecision) {
        assertFalse("Expected blocked but was $decision", decision.allowed)
        assertEquals(status, decision.status)
        assertTrue(decision.reason.isNotBlank())
    }

    @Test
    fun `default rule allows`() = assertAllowed(evaluate())

    @Test
    fun `disabled app is blocked`() =
        assertBlocked(RuleDecision.STATUS_APP_DISABLED, evaluate(rule.copy(enabled = false)))

    @Test
    fun `screen gating blocks only when enabled and screen is on`() {
        val gated = rule.copy(onlyWhenScreenOff = true)
        assertBlocked(RuleDecision.STATUS_SCREEN_ON, evaluate(gated, isScreenOn = true))
        assertAllowed(evaluate(gated, isScreenOn = false))
        assertAllowed(evaluate(rule, isScreenOn = true))
    }

    @Test
    fun `same-day quiet hours include start and exclude end`() {
        val quiet = rule.copy(quietStartMinute = 540, quietEndMinute = 600)
        assertAllowed(evaluate(quiet, minute = 539))
        assertBlocked(RuleDecision.STATUS_QUIET_HOURS, evaluate(quiet, minute = 540))
        assertBlocked(RuleDecision.STATUS_QUIET_HOURS, evaluate(quiet, minute = 599))
        assertAllowed(evaluate(quiet, minute = 600))
    }

    @Test
    fun `quiet hours wrap past midnight`() {
        val quiet = rule.copy(quietStartMinute = 22 * 60, quietEndMinute = 7 * 60)
        assertAllowed(evaluate(quiet, minute = 22 * 60 - 1))
        for (minute in listOf(22 * 60, 1439, 0, 7 * 60 - 1)) {
            assertBlocked(RuleDecision.STATUS_QUIET_HOURS, evaluate(quiet, minute = minute))
        }
        assertAllowed(evaluate(quiet, minute = 7 * 60))
    }

    @Test
    fun `quiet hours ending at midnight cover the evening only`() {
        val quiet = rule.copy(quietStartMinute = 22 * 60, quietEndMinute = 0)
        assertBlocked(RuleDecision.STATUS_QUIET_HOURS, evaluate(quiet, minute = 1439))
        assertAllowed(evaluate(quiet, minute = 0))
    }

    @Test
    fun `equal start and end turn quiet hours off`() =
        assertAllowed(evaluate(rule.copy(quietStartMinute = 720, quietEndMinute = 720), minute = 720))

    @Test
    fun `cooldown blocks until the interval has fully elapsed`() {
        val limited = rule.copy(minCooldownSeconds = 60)
        assertBlocked(RuleDecision.STATUS_COOLDOWN, evaluate(limited, lastSentMs = now))
        assertBlocked(RuleDecision.STATUS_COOLDOWN, evaluate(limited, lastSentMs = now - 59_999))
        assertAllowed(evaluate(limited, lastSentMs = now - 60_000))
    }

    @Test
    fun `cooldown reason rounds the remaining time up`() {
        val decision = evaluate(rule.copy(minCooldownSeconds = 60), lastSentMs = now - 58_500)
        assertEquals("Cooldown active for another 2 s", decision.reason)
    }

    @Test
    fun `cooldown is ignored when off, never sent, or clock moved back`() {
        assertAllowed(evaluate(rule, lastSentMs = now))
        assertAllowed(evaluate(rule.copy(minCooldownSeconds = 60), lastSentMs = 0))
        assertAllowed(evaluate(rule.copy(minCooldownSeconds = 60), lastSentMs = now + 3_600_000))
    }

    @Test
    fun `long cooldown does not overflow`() {
        val limited = rule.copy(minCooldownSeconds = Int.MAX_VALUE)
        assertBlocked(RuleDecision.STATUS_COOLDOWN, evaluate(limited, lastSentMs = now - 1))
    }

    @Test
    fun `mute keyword matches title or text as case-insensitive substring`() {
        val muted = rule.copy(muteKeywordsCsv = "promo, SALE")
        val inTitle = evaluate(muted, title = "Big PROMOTION", text = "")
        assertBlocked(RuleDecision.STATUS_MUTED_KEYWORD, inTitle)
        assertTrue(inTitle.reason.contains("promo"))
        assertBlocked(RuleDecision.STATUS_MUTED_KEYWORD, evaluate(muted, text = "Summer sale today"))
        assertAllowed(evaluate(muted))
    }

    @Test
    fun `allow keywords require at least one match in title or text`() {
        val filtered = rule.copy(allowKeywordsCsv = "urgent, alice")
        assertAllowed(evaluate(filtered, title = "ALICE", text = "hi"))
        assertAllowed(evaluate(filtered, title = "Bob", text = "This is Urgent!"))
        assertBlocked(RuleDecision.STATUS_NO_ALLOWED_KEYWORD, evaluate(filtered, title = "Bob", text = "hi"))
    }

    @Test
    fun `mute keyword beats allow keyword`() {
        val both = rule.copy(allowKeywordsCsv = "alice", muteKeywordsCsv = "lunch")
        assertBlocked(RuleDecision.STATUS_MUTED_KEYWORD, evaluate(both))
    }

    @Test
    fun `blank keyword entries are ignored`() =
        assertAllowed(evaluate(rule.copy(allowKeywordsCsv = " , ,", muteKeywordsCsv = ",, ")))

    @Test
    fun `missing title and text never match a keyword`() {
        assertAllowed(evaluate(rule.copy(muteKeywordsCsv = "null"), title = null, text = null))
        assertBlocked(
            RuleDecision.STATUS_NO_ALLOWED_KEYWORD,
            evaluate(rule.copy(allowKeywordsCsv = "urgent"), title = null, text = null),
        )
    }

    @Test
    fun `checks run in the documented order`() {
        var current = rule.copy(
            enabled = false,
            onlyWhenScreenOff = true,
            quietStartMinute = 0,
            quietEndMinute = 1439,
            minCooldownSeconds = 60,
            muteKeywordsCsv = "lunch",
            allowKeywordsCsv = "missing",
        )
        fun status() = evaluate(current, isScreenOn = true, lastSentMs = now).status

        assertEquals(RuleDecision.STATUS_APP_DISABLED, status())
        current = current.copy(enabled = true)
        assertEquals(RuleDecision.STATUS_SCREEN_ON, status())
        current = current.copy(onlyWhenScreenOff = false)
        assertEquals(RuleDecision.STATUS_QUIET_HOURS, status())
        current = current.copy(quietEndMinute = 0)
        assertEquals(RuleDecision.STATUS_COOLDOWN, status())
        current = current.copy(minCooldownSeconds = 0)
        assertEquals(RuleDecision.STATUS_MUTED_KEYWORD, status())
        current = current.copy(muteKeywordsCsv = "")
        assertEquals(RuleDecision.STATUS_NO_ALLOWED_KEYWORD, status())
        current = current.copy(allowKeywordsCsv = "")
        assertEquals(RuleDecision.STATUS_ALLOWED, status())
    }
}
