// SPDX-License-Identifier: AGPL-3.0-or-later

package com.teslor.sms_telebot

/**
 * Text read from a notification's extras. Kept free of Android types so the
 * body and dedup rules below can be unit-tested on a plain JVM.
 */
data class PushFields(
    val title: String = "",
    val bigTitle: String = "",
    val text: String = "",
    val bigText: String = "",
    val subText: String = "",
    val summaryText: String = "",
    val infoText: String = "",
    val textLines: List<String> = emptyList(),
    val messages: List<String> = emptyList(),
)

object PushText {
    /** Leaves room for the sender/time header under Telegram's 4096-character message limit. */
    const val MAX_LEN = 3500

    fun body(fields: PushFields): String {
        val full = bodyLines(fields).joinToString("\n")
        return if (full.length > MAX_LEN) full.take(MAX_LEN).trimEnd() + "..." else full
    }

    fun bodyLines(fields: PushFields): List<String> {
        val lines = mainLines(fields).toMutableList()

        // Apps (banks especially) put details such as the account or card in the expanded
        // title, sub text, summary or info text. Add each one unless it is already shown.
        fun shown(value: String): Boolean =
            (fields.title + "\n" + lines.joinToString("\n")).contains(value, ignoreCase = true)

        val bigTitle = splitBodyLines(fields.bigTitle)
        if (bigTitle.isNotEmpty() && !shown(bigTitle.joinToString("\n"))) lines.addAll(0, bigTitle)

        for (extra in listOf(fields.subText, fields.summaryText, fields.infoText)) {
            val value = splitBodyLines(extra)
            if (value.isNotEmpty() && !shown(value.joinToString("\n"))) lines.addAll(value)
        }
        return lines
    }

    /**
     * Grouped (inbox) and messaging notifications repeat earlier entries on every update,
     * so only their newest entry is taken.
     */
    private fun mainLines(fields: PushFields): List<String> {
        val shortText = fields.text.trim()

        val textLines = fields.textLines.map { it.trim() }.filter { it.isNotEmpty() }
        if (textLines.isNotEmpty()) return listOf(textLines.last())

        val lastMessage = fields.messages.map { it.trim() }.lastOrNull { it.isNotEmpty() }
        if (lastMessage != null && !lastMessage.equals(shortText, ignoreCase = true)) return listOf(lastMessage)

        val bigText = fields.bigText.trim()
        if (bigText.isNotEmpty() && !bigText.equals(shortText, ignoreCase = true)) {
            val t = shortText.takeIf { it.isNotEmpty() && bigText.endsWith(it, ignoreCase = true) } ?: bigText
            return splitBodyLines(t)
        }

        if (shortText.isNotEmpty()) return splitBodyLines(shortText)
        return emptyList()
    }

    /**
     * Key used to drop repeats. An app sets a new `when` timestamp for each new notification,
     * while an update or re-post of the same notification keeps it. Including it lets two
     * alerts with identical text (e.g. two identical transfers) both through, while re-posts
     * are still dropped. When `when` is unset, the post time's minute stands in for it.
     */
    fun dedupKey(
        sender: String, body: String, id: Int, tag: String?,
        isCall: Boolean, postTime: Long, whenMs: Long,
    ): String {
        val base = "${normalizeForDedup(sender)}|$body|$id|$tag"
        // Avoid repeating pushes for the same call in short interval
        if (isCall) return "$base|${postTime / 40_000L}"
        val instant = if (whenMs > 0) "w$whenMs" else "p${postTime / 60_000L}"
        return "$base|$instant"
    }

    /** Identifies a push by what it says, regardless of notification id, tag or timestamp. */
    fun contentKey(sender: String, body: String) = "${normalizeForDedup(sender)}|$body"

    fun splitBodyLines(raw: String) = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun normalizeForDedup(text: String) = text.filterNot { it in " +-()" }
}

/**
 * Remembers recently forwarded content so that an app posting the same alert twice
 * (re-posted with a new timestamp, posted under a different id or tag, or two posts
 * processed at the same moment) is forwarded once. Thread-safe: of several concurrent
 * calls with the same key, exactly one returns false.
 */
class RecentContent(private val windowMs: Long, private val maxEntries: Int = 500) {
    private val seenAt = LinkedHashMap<String, Long>()

    /** True if [key] was recorded within the window before [now]; otherwise records it and returns false. */
    @Synchronized
    fun checkAndRecord(key: String, now: Long): Boolean {
        val age = seenAt[key]?.let { now - it }
        if (age != null && age in 0 until windowMs) return true

        seenAt.remove(key)
        seenAt[key] = now
        val iterator = seenAt.entries.iterator()
        while (iterator.hasNext()) {
            val (_, at) = iterator.next()
            if (seenAt.size > maxEntries || now - at !in 0 until windowMs) iterator.remove() else break
        }
        return false
    }

    @Synchronized
    internal fun size() = seenAt.size
}
