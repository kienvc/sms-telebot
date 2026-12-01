// SPDX-License-Identifier: AGPL-3.0-or-later

package com.teslor.sms_telebot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PushTextTest {

    private fun key(
        body: String = "TK 0123 +50,000 VND",
        isCall: Boolean = false,
        postTime: Long = 1_000L,
        whenMs: Long = 1_000L,
    ) = PushText.dedupKey("Bank: Balance change", body, 7, null, isCall, postTime, whenMs)

    // --- dedup ---

    @Test
    fun identicalAlertsPostedAsNewNotificationsAreBothForwarded() {
        assertNotEquals(key(whenMs = 1_000L), key(whenMs = 2_000L))
    }

    @Test
    fun repostOfTheSameNotificationIsDropped() {
        assertEquals(key(postTime = 1_000L, whenMs = 1_000L), key(postTime = 9_000L, whenMs = 1_000L))
    }

    @Test
    fun differentTextIsNeverDropped() {
        assertNotEquals(key(body = "+50,000 VND"), key(body = "+60,000 VND"))
    }

    @Test
    fun unsetWhenFallsBackToPostTimeMinute() {
        assertEquals(key(postTime = 60_000L, whenMs = 0L), key(postTime = 119_999L, whenMs = 0L))
        assertNotEquals(key(postTime = 60_000L, whenMs = 0L), key(postTime = 120_000L, whenMs = 0L))
    }

    @Test
    fun callsKeepTheFortySecondWindowAndIgnoreWhen() {
        assertEquals(
            key(isCall = true, postTime = 0L, whenMs = 1L),
            key(isCall = true, postTime = 39_999L, whenMs = 2L),
        )
        assertNotEquals(key(isCall = true, postTime = 0L), key(isCall = true, postTime = 40_000L))
    }

    // --- length ---

    @Test
    fun bodyUpToMaxLenIsKeptWhole() {
        val text = "x".repeat(3_500)
        assertEquals(text, PushText.body(PushFields(text = text)))
    }

    @Test
    fun longerBodyIsTruncatedWithEllipsis() {
        val body = PushText.body(PushFields(text = "x".repeat(5_000)))
        assertEquals(3_503, body.length)
        assertTrue(body.endsWith("..."))
    }

    // --- fields ---

    @Test
    fun bigTextIsPreferredOverShortText() {
        val fields = PushFields(text = "+50,000 VND", bigText = "TK 0123 +50,000 VND\nSD: 1,000,000 VND")
        assertEquals(listOf("TK 0123 +50,000 VND", "SD: 1,000,000 VND"), PushText.bodyLines(fields))
    }

    @Test
    fun subSummaryAndInfoTextAreAdded() {
        val fields = PushFields(
            title = "Balance change",
            text = "+50,000 VND",
            subText = "Account 0123",
            summaryText = "Card *5678",
            infoText = "Ref FT123",
        )
        assertEquals(
            listOf("+50,000 VND", "Account 0123", "Card *5678", "Ref FT123"),
            PushText.bodyLines(fields),
        )
    }

    @Test
    fun expandedTitleGoesFirstWhenItDiffersFromTitle() {
        val fields = PushFields(title = "Bank", bigTitle = "Balance change TK 0123", text = "+50,000 VND")
        assertEquals(listOf("Balance change TK 0123", "+50,000 VND"), PushText.bodyLines(fields))
    }

    @Test
    fun extrasAlreadyShownAreNotRepeated() {
        val fields = PushFields(
            title = "Balance change",
            bigTitle = "balance change",
            text = "TK 0123 +50,000 VND",
            subText = "TK 0123",
            infoText = "BALANCE CHANGE",
        )
        assertEquals(listOf("TK 0123 +50,000 VND"), PushText.bodyLines(fields))
    }

    @Test
    fun groupedNotificationForwardsOnlyItsNewestLine() {
        val fields = PushFields(text = "3 new", textLines = listOf("old 1", " ", "new"))
        assertEquals(listOf("new"), PushText.bodyLines(fields))
    }

    @Test
    fun messagingNotificationForwardsOnlyItsLastMessage() {
        val fields = PushFields(text = "2 new messages", messages = listOf("hi", "latest", ""))
        assertEquals(listOf("latest"), PushText.bodyLines(fields))
    }

    @Test
    fun bigTextEndingWithShortTextForwardsOnlyTheShortText() {
        val fields = PushFields(text = "latest", bigText = "older\nlatest")
        assertEquals(listOf("latest"), PushText.bodyLines(fields))
    }

    @Test
    fun blankLinesAreDroppedAndLinesTrimmed() {
        assertEquals(listOf("a", "b"), PushText.bodyLines(PushFields(text = "  a \n\n  b  ")))
    }

    @Test
    fun notificationWithOnlyATitleHasEmptyBody() {
        assertEquals("", PushText.body(PushFields(title = "Bank")))
    }
}
