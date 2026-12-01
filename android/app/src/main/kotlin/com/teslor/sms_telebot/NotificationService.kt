// Copyright (c) 2025-2026 Pavel D. (teslor)
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.teslor.sms_telebot

import android.app.Notification
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class NotificationService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    companion object {
        private const val TAG = "NotificationService"

        // Bank alerts carry the time and new balance, so two real transactions never share
        // text; identical text within this window is the same alert posted twice.
        private const val SAME_CONTENT_WINDOW_MS = 2 * 60_000L
        private val recentPushes = RecentContent(SAME_CONTENT_WINDOW_MS)
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null || sbn.packageName == packageName) return

        val now = System.currentTimeMillis()
        val postTime = if (sbn.postTime > 0) sbn.postTime else now
        if (kotlin.math.abs(now - postTime) > TimeUnit.DAYS.toMillis(2)) return // drop old pushes

        val notification = sbn.notification ?: return
        if (sbn.isOngoing && notification.category != Notification.CATEGORY_CALL) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val dbManager = DbManager.getInstance(applicationContext)
        val settings = dbManager.getSettings(listOf("isRunning", "forwardPushes", "pushedAppsJson"))
        if (settings["isRunning"] != "1" || settings["forwardPushes"] != "1") return
        val pushedAppsJson = settings["pushedAppsJson"]
        if (pushedAppsJson.isNullOrBlank() || !pushedAppsJson.contains("\"${sbn.packageName}\"")) return

        serviceScope.launch {
            try {
                processNotification(sbn, notification, postTime)
            } catch (e: Exception) {
                AppLog.e(TAG, "Failed to process notification from ${sbn.packageName}", e)
            }
        }
    }

    private fun processNotification(sbn: StatusBarNotification, notification: Notification, postTime: Long) {
        val extras = notification.extras ?: return

        val fields = readFields(extras)
        val title = fields.title
        val body = PushText.body(fields)
        if (title.isBlank() && body.isEmpty()) return

        val appLabel = getAppLabel(sbn.packageName)
        val sender = when {
            title.isBlank() -> appLabel
            title.equals(appLabel, ignoreCase = true) -> appLabel
            else -> "$appLabel: $title"
        }

        val isCall = notification.category == Notification.CATEGORY_CALL
        val rawId = PushText.dedupKey(
            sender = sender,
            body = body,
            id = sbn.id,
            tag = sbn.tag,
            isCall = isCall,
            postTime = postTime,
            whenMs = notification.`when`,
        )
        val pushId = MessageHelpers.generateId(rawId)
        AppLog.d(TAG) {
            "Processing push (key=${sbn.key}, when=${notification.`when`}, cat=${notification.category}, on=${sbn.isOngoing})"
        }

        if (!isCall && recentPushes.checkAndRecord(PushText.contentKey(sender, body), System.currentTimeMillis())) {
            AppLog.d(TAG) { "Same content posted again within the window, skipped (key=${sbn.key})" }
            return
        }

        MessageProcessor.processAndForward(
            context = applicationContext,
            id = pushId,
            type = "push",
            sender = sender,
            body = body,
            simInfo = null,
            sourceAt = postTime,
            receivedAt = System.currentTimeMillis()
        )
    }

    private fun readFields(extras: Bundle): PushFields {
        fun text(key: String) = extras.getCharSequence(key)?.toString()?.trim().orEmpty()

        // Structured per-message array (Android 7.0+)
        var messages: List<String> = emptyList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            @Suppress("DEPRECATION")
            val parcels = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            messages = parcels?.mapNotNull { (it as? Bundle)?.getCharSequence("text")?.toString() }.orEmpty()
        }

        return PushFields(
            title = text(Notification.EXTRA_TITLE),
            bigTitle = text(Notification.EXTRA_TITLE_BIG),
            text = text(Notification.EXTRA_TEXT),
            bigText = text(Notification.EXTRA_BIG_TEXT),
            subText = text(Notification.EXTRA_SUB_TEXT),
            summaryText = text(Notification.EXTRA_SUMMARY_TEXT),
            infoText = text(Notification.EXTRA_INFO_TEXT),
            textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.mapNotNull { it?.toString() }.orEmpty(),
            messages = messages,
        )
    }

    private fun getAppLabel(packageName: String): String {
        return try {
            val pm = packageManager
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo).toString()
        } catch (_: Exception) {
            packageName
        }
    }
}
