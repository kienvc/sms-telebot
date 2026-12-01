// Copyright (c) 2025-2026 Pavel D. (teslor)
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.teslor.sms_telebot

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object MessageProcessor {

    private const val TAG = "MessageProcessor"

    fun processAndForward(
        context: Context,
        id: String,
        type: String,
        sender: String,
        body: String,
        simInfo: String?,
        sourceAt: Long,
        receivedAt: Long
    ) {
        val dbManager = DbManager.getInstance(context)

        // Check if the message has already been processed in its time window
        if (dbManager.messageExists(id)) {
            AppLog.d(TAG) { "Duplicate skipped (type=$type sender=$sender len=${body.length})" }
            return
        }

        // Iterate through active forwarding rules and check filters
        val activeRules = dbManager.getActiveRules()
        val matchedRuleIds = mutableListOf<Int>()
        for (rule in activeRules) {
            if (rule.filterMode == 0) {
                matchedRuleIds.add(rule.id)
            } else {
                val filters = MessageFilters.fromJson(rule.filtersJson)
                val isMatched = MessageFilters.checkFilters(
                    mode = rule.filterMode,
                    sender = sender,
                    body = body,
                    filters = filters
                )
                if (isMatched) matchedRuleIds.add(rule.id)
            }
        }
        if (matchedRuleIds.isEmpty()) {
            AppLog.d(TAG) { "Message filtered out (type=$type sender=$sender len=${body.length})" }
            return
        }

        // Save message data to messages_history
        dbManager.insertMessagesHistory(
            id = id,
            type = type,
            sender = sender,
            body = body,
            simInfo = simInfo,
            sourceAt = sourceAt,
            receivedAt = receivedAt,
            status = SendStatus.RECEIVED
        )

        // Check if ALL matched rules require internet connection
        val matchedRules = activeRules.filter { matchedRuleIds.contains(it.id) }
        val requiresNetwork = matchedRules.all { SendProviderGateway.requiresNetwork(it.provider) }

        // Prepare WorkManager input
        val inputData = Data.Builder()
            .putString("message_id", id)
            .putIntArray("rule_ids", matchedRuleIds.toIntArray())
            .build()

        // Set constraints dynamically based on provider requirements
        val constraintsBuilder = Constraints.Builder()
        if (requiresNetwork) {
            constraintsBuilder.setRequiredNetworkType(NetworkType.CONNECTED)
        }
        val constraints = constraintsBuilder.build()

        // Expedited work tries to run ASAP; if quota is exceeded, it falls back
        val request = OneTimeWorkRequestBuilder<ForwardWorker>()
            .setInputData(inputData)
            .setConstraints(constraints)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            // Retry a failed send after 10 s, then 20 s, 40 s... (WorkManager's default starts at 30 s)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .addTag(ForwardWorker.TAG)
            .build()

        // Ensure only one work request is enqueued per message id
        WorkManager.getInstance(context).enqueueUniqueWork(
            "$type:$id",
            ExistingWorkPolicy.KEEP,
            request
        )
    }
}
