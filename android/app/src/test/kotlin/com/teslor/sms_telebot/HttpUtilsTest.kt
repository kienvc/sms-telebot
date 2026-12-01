// SPDX-License-Identifier: AGPL-3.0-or-later

package com.teslor.sms_telebot

import java.util.concurrent.TimeUnit
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class HttpUtilsTest {

    private val server = MockWebServer()

    @After
    fun stopServer() = server.shutdown()

    /**
     * Reproduces the delayed alerts: the network had dropped the idle connection from the
     * previous send, so a request written to it never got an answer. This server answers
     * only requests that arrive on a new connection.
     */
    @Test
    fun everySendWorksEvenWhenPreviousConnectionsAreDead() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.sequenceNumber == 0) MockResponse().setBody("{\"ok\":true}")
                else MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
        }
        server.start()

        // Shares the app client's connection pool; the short timeout only keeps a failure quick.
        val client = HttpUtils.client.newBuilder().callTimeout(3, TimeUnit.SECONDS).build()
        for (send in 1..3) {
            client.newCall(Request.Builder().url(server.url("/sendMessage")).build()).execute().use {
                assertEquals("send $send", 200, it.code)
                assertEquals("send $send", "{\"ok\":true}", it.body!!.string())
            }
        }
    }
}
