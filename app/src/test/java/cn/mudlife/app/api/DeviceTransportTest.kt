package cn.mudlife.app.api

import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceTransportTest {
    @Test fun queuedCallsKeepOriginalAccountAfterSwitchOrLogout() {
        try {
            NetworkModule.updateAuth("login-a", "user-a", "default-a", "home-a", "phone-a")
            NetworkModule.setProjectAccounts(mapOf("other" to "other-a"))
            val api = NetworkModule.apiService
            val wallet = api.getWallet()
            val bills = api.getBillList("2026-10", projectId = "other")
            val explicit = api.getBillList("2026-10", projectId = "other", accountId = "selected")
            val sms = api.getVerificationCode("recipient", secret = "fixture")

            NetworkModule.updateAuth("login-b", "user-b", "default-b", "home-b", "phone-b")
            val next = api.getWallet()
            NetworkModule.clearAuth()

            val walletUrl = wallet.request().url
            assertEquals("login-a", walletUrl.queryParameter("loginCode"))
            assertEquals("user-a", walletUrl.queryParameter("userId"))
            assertEquals("phone-a", walletUrl.queryParameter("telephone"))
            assertEquals("home-a", walletUrl.queryParameter("projectId"))
            assertEquals("default-a", walletUrl.queryParameter("accountId"))
            assertEquals(listOf("other-a"), bills.request().url.queryParameterValues("accountId"))
            assertEquals(listOf("other"), bills.request().url.queryParameterValues("projectId"))
            assertEquals(listOf("selected"), explicit.request().url.queryParameterValues("accountId"))
            assertEquals("login-b", next.request().url.queryParameter("loginCode"))
            assertEquals(null, api.getWallet().request().url.queryParameter("loginCode"))
            assertEquals(null, sms.request().url.queryParameter("loginCode"))
        } finally {
            NetworkModule.clearAuth()
        }
    }

    @Test(timeout = 8000) fun temporaryServiceFailureDoesNotReplayValvePost() {
        val calls = AtomicInteger()
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = thread(isDaemon = true) {
                try {
                    while (!server.isClosed) server.accept().use { peer ->
                        val reader = peer.getInputStream().bufferedReader()
                        while (!reader.readLine().isNullOrEmpty()) { /* Consume the request headers. */ }
                        calls.incrementAndGet()
                        peer.getOutputStream().write(("HTTP/1.1 503 Service Unavailable\r\n" +
                            "Retry-After: 0\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                    }
                } catch (e: SocketException) { if (!server.isClosed) throw e }
            }
            try {
                val body = SingleSendBody(FormBody.Builder().add("sn", "fixture").build())
                val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/").post(body).build()
                OkHttpClient.Builder().retryOnConnectionFailure(false).build().newCall(request).execute().use {
                    assertEquals(503, it.code)
                }
                assertEquals(1, calls.get())
            } finally {
                server.close()
                worker.join(1000)
            }
        }
    }
}
