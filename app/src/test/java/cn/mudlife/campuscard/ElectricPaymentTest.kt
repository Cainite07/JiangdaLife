package cn.mudlife.campuscard

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [36])
class ElectricPaymentTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("electric_payment_fixture", 0)
    private fun reopen() = SessionStore(app) { prefs }
    private fun start(): SessionStore {
        prefs.edit().clear().putString("selected_account", "A").putString("access_token", "fixture").commit()
        val session = reopen()
        assertFalse(session.beginPayment("A", "electric", 1, "0.01", "0.54"))
        assertFalse(session.beginPayment("A", "electric", 20002, "370.41", "0.54"))
        assertFalse(session.beginPayment("A", "electric", 20002, "370", "0.54"))
        assertTrue(session.beginPayment("A", "electric", 5400, "100", "0.54"))
        session.recordPaymentRoute("electric", "target")
        assertTrue(session.canResumeElectric)
        return session
    }

    private fun response(id: String = "target", amount: String = "54.00") = JSONObject().put("orderList",
        JSONArray().put(JSONObject().put("orderid", id).put("tranamt", amount).put("status", 1)))

    private fun list() = JSONObject().put("accountList", JSONArray()
        .put(JSONObject().put("TURNOVERID", "other").put("TRANAMT", 54))
        .put(JSONObject().put("TURNOVERID", "bill").put("TRANAMT", 54)))

    private fun detail(turnover: String, flag: String, amount: String = "54.00") =
        JSONObject().put("turnoverBean", JSONObject().put("turnoverid", turnover).put("tranamt", amount)
            .put("orderBean", JSONObject().put("orderid", if (turnover == "bill") "target" else "other-order")
                .put("flag", flag).put("entryMsg", "<b>电表离线</b>")))

    private fun checkEntry(session: SessionStore, flag: String, amount: String = "54.00") = runBlocking {
        val payment = requireNotNull(PendingPayment.capture(session))
        payment.reconcile(session) { path, params, bearer ->
            assertNull(bearer)
            when (path) {
                "/charge/order/personal_data" -> { assertEquals("target", params["orderid"]); response() }
                "/charge/turnover/app_account" -> { assertEquals("408", params["feeitemid"]); list() }
                "/charge/turnover/appAccountDetail" -> {
                    val turnover = params.getValue("turnoverid")
                    if (turnover == "other") detail(turnover, "01") else detail(turnover, flag, amount)
                }
                else -> error("Unexpected endpoint")
            }
        }
    }

    @Test fun failedCreditIsRetainedUntilTheSameOrderIsCredited() {
        val session = start()
        val failure = requireNotNull(checkEntry(session, "12"))
        assertEquals(PaymentState.ENTRY_FAILED, failure.state)
        assertFalse(failure.confirmed)
        assertEquals("电表离线", failure.reason)
        val reopened = reopen()
        assertEquals(failure, reopened.pendingElectricEntry)
        reopened.recordPaymentRoute("electric", "unexpected")
        assertEquals("target", reopened.pendingOrderId)
        assertTrue(reopened.canDismissPending)
        assertFalse(reopened.canResumeElectric)
        assertFalse(reopened.beginPayment("A", "electric", 5400, "100", "0.54"))
        assertEquals(failure, checkEntry(reopened, "00"))
        assertEquals("target", reopened.pendingOrderId)
        assertEquals(PaymentState.CREDITED, checkEntry(reopened, "01")?.state)
        assertNull(reopen().pendingElectricEntry)
        assertEquals("", reopened.pendingCheckout)
    }

    @Test fun anotherOrderOrWrongAmountOrUnknownFlagCannotConfirmCredit() {
        val session = start()
        assertEquals(PaymentState.ENTRY_PENDING, checkEntry(session, "01", "55.00")?.state)
        assertEquals(PaymentState.ENTRY_PENDING, checkEntry(session, "")?.state)
        assertFalse(reopen().canResumeElectric)
        assertEquals("target", session.pendingOrderId)
        session.clearPending()
        assertNull(reopen().pendingElectricEntry)
    }

    @Test fun networkLossAfterPaymentDoesNotEnablePaymentAgain() {
        val session = start()
        val payment = requireNotNull(PendingPayment.capture(session))
        assertThrows(IOException::class.java) {
            runBlocking {
                payment.reconcile(session) { path, _, _ ->
                    if (path.endsWith("/personal_data")) response() else throw IOException("offline")
                }
            }
        }
        assertEquals(PaymentState.ENTRY_PENDING, reopen().pendingElectricEntry?.state)
        assertFalse(reopen().canResumeElectric)
    }

    @Test fun oldOrdersCanBeCheckedButNotRepaidAndOtherAccountsCannotSeeTheirResult() {
        val session = start()
        prefs.edit().remove("pending_quantity").remove("pending_price").commit()
        assertFalse(session.canResumeElectric)
        assertEquals(PaymentState.ENTRY_FAILED, checkEntry(session, "02")?.state)
        prefs.edit().putString("selected_account", "B").commit()
        assertNull(session.pendingElectricEntry)
        assertFalse(session.canDismissPending)
        assertNull(PendingPayment.capture(session))
    }

    @Test fun mismatchedPaymentAndLateResponsesDoNotTouchTheRecordedOrder() {
        val session = start()
        val payment = requireNotNull(PendingPayment.capture(session))
        runBlocking {
            for (result in listOf(response(id = "other"), response(amount = "0.01"))) {
                assertEquals(PaymentState.UNKNOWN, payment.reconcile(session) { _, _, _ -> result }?.state)
            }
            assertNull(payment.reconcile(session) { _, _, _ ->
                prefs.edit().putString("pending_order_id", "new-order").commit()
                response()
            })
        }
        assertNull(session.pendingElectricEntry)
        assertEquals("new-order", session.pendingOrderId)
    }

    @Test fun campusCardPaymentStillCompletesWithoutLookingUpElectricity() {
        val session = start()
        session.clearPending()
        assertTrue(session.beginPayment("A", "card", 5400))
        session.recordPaymentRoute("https://ykt.ujs.edu.cn/payment/?orderid=target&token=example-token", "target")
        val result = runBlocking {
            requireNotNull(PendingPayment.capture(session)).reconcile(session) { path, _, token ->
                assertEquals("/charge/order/personal_data", path)
                assertEquals("example-token", token)
                response()
            }
        }
        assertEquals(PaymentState.PAID, result?.state)
        assertTrue(session.pendingCheckout.isBlank())
    }
}
