package cn.mudlife.app.ui

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import cn.mudlife.app.QrScanActivity
import cn.mudlife.app.api.NetworkModule
import cn.mudlife.app.api.QzxyService
import cn.mudlife.app.data.DeviceCommands
import cn.mudlife.app.model.ActiveOrder
import cn.mudlife.app.model.DeviceInfo
import cn.mudlife.app.utils.PrefsHelper
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [36])
class DeviceActionTest {
    @Test fun deviceQrUsesTheNumberOrMacInsteadOfWordsFromTheUrl() {
        assertEquals("62591102", QrScanActivity.parseSnCode("X,G,62591102"))
        assertEquals("AB123456", QrScanActivity.parseSnCode("https://example.invalid/scan/ab123456"))
        assertEquals("001122AABBCC", QrScanActivity.parseSnCode("00-11-22-aa-bb-cc"))
        assertEquals("001122AABBCC", QrScanActivity.parseSnCode("https://example.invalid/device?sn=&MacAddress=00%3A11%3A22%3Aaa%3Abb%3Acc"))
        assertNull(QrScanActivity.parseSnCode("https://example.invalid/download"))
    }

    @Test fun cancelDuringLookupNeverSendsAnOpenCommand() = checkDismiss(beforeSubmit = true)
    @Test fun hidingAnAlreadySubmittedStartStillConfirmsTheOrder() = checkDismiss(beforeSubmit = false)

    @Test fun widgetFillingInTheOrderNumberDoesNotCloseRunningWater() {
        val model = fixture { path -> check(path == "list"); "[]" }
        try {
            model.initManagers()
            val attempt = ActiveOrder("water", "", "饮水机", "mac", "🚰", 0.0)
            model.activeOrders.add(attempt)
            model.showerSnCode = attempt.snCode
            model.isShowering = true
            PrefsHelper.writeDeviceOrder(attempt.snCode, attempt.copy(orderNo = "confirmed"))
            model.reloadDeviceOrders()
            assertEquals("confirmed", model.currentOrderNo)
            assertEquals("confirmed", model.activeOrders.single().orderNo)
            assertFalse(model.showAutoCloseDialog)
        } finally {
            model.viewModelScope.cancel()
            PrefsHelper.clearActiveOrders()
        }
    }

    @Test fun repeatedConfirmationSendsOneChangeAndDoesNotReportAnInactiveCodeAsActive() {
        val changes = AtomicInteger()
        val model = fixture { path ->
            when (path) {
                "set" -> { changes.incrementAndGet(); "{}" }
                "update" -> "{}"
                "new" -> """{"useCode":"12345678","useCodeStatus":0}"""
                else -> error("Unexpected request: $path")
            }
        }
        try {
            model.candidateUseCode = "12345678"
            model.showDryerCodeModal = true
            model.confirmUseCandidateCode()
            model.confirmUseCandidateCode()
            until { !model.savingUseCode }
            assertEquals(1, changes.get())
            assertEquals("12345678", PrefsHelper.useCode)
            assertFalse(PrefsHelper.useCodeStatus)
            assertFalse(model.showDryerCodeModal)
            assertEquals("新码已设置，当前未开启", model.toastMessage)
        } finally {
            model.viewModelScope.cancel()
        }
    }

    private fun fixture(dataFor: (String) -> String): MainViewModel {
        PrefsHelper.init(RuntimeEnvironment.getApplication())
        PrefsHelper.clearActiveOrders()
        PrefsHelper.loginCode = "fixture-token"
        PrefsHelper.userId = "fixture-user"
        NetworkModule.restoreFromPrefs()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val data = dataFor(chain.request().url.encodedPath.substringAfterLast('/'))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("""{"success":true,"data":$data}""".toResponseBody()).build()
        }.build()
        val service = Retrofit.Builder().baseUrl("https://fixture.invalid/").client(client)
            .build().create(QzxyService::class.java)
        return MainViewModel(deviceService = service)
    }

    private fun until(done: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!done() && System.nanoTime() < deadline) {
            main.idleFor(50, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        assertTrue(done())
    }

    private fun checkDismiss(beforeSubmit: Boolean) {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val opens = AtomicInteger()
        val model = fixture { path ->
            if (path == "rateOrder") opens.incrementAndGet()
            if (path == (if (beforeSubmit) "using" else "rateOrder")) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            when (path) {
                "using" -> "null"
                "rateOrder" -> "{}"
                "downRateResult" -> """{"state":0,"orderNo":"water-order"}"""
                else -> error("Unexpected request: $path")
            }
        }
        try {
            model.selectedDevice = DeviceInfo(1, "饮水机", "dispenser", "fixture", 0.0, 1)
            model.startShower()
            until { entered.count == 0L }
            assertEquals(!beforeSubmit, model.startSubmitted)
            model.dismissDeviceStart()
            release.countDown()
            until { !DeviceCommands.isBusy("dispenser") }
            assertEquals(if (beforeSubmit) 0 else 1, opens.get())
            assertEquals(!beforeSubmit, model.isShowering)
            assertEquals(if (beforeSubmit) null else "water-order", PrefsHelper.getActiveOrders().singleOrNull()?.orderNo)
        } finally {
            release.countDown()
            model.viewModelScope.cancel()
            PrefsHelper.clearActiveOrders()
        }
    }
}
