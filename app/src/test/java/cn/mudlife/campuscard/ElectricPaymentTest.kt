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

    @Test fun paidElectricityReturnsOnlyAfterTheOriginalCardIsVerifiedAgain() {
        val session = start()
        val failed = checkEntry(session, "12")
        session.clear(keepPaidElectricity = true)
        assertFalse(session.hasSession)
        assertTrue(session.pendingCheckout.isEmpty())
        assertFalse(prefs.all.values.any { it.toString().contains("fixture") })
        fun login(account: String): SessionStore {
            val store = reopen()
            store.save("login-$account")
            assertNull(store.pendingElectricEntry)
            assertTrue(store.selectAccount(store.token, account, CampusCard(account, "", "", account, null, null, emptyList(), false)))
            return store
        }
        val other = login("B")
        assertNull(other.pendingElectricEntry)
        assertTrue(other.pendingCheckout.isEmpty())
        other.clear(keepPaidElectricity = true)
        val owner = login("A")
        assertEquals(failed, owner.pendingElectricEntry)
        assertFalse(owner.canResumeElectric)
        assertEquals("target", owner.pendingOrderId)
        assertEquals(PaymentState.CREDITED, checkEntry(owner, "01")?.state)
        owner.clear(keepPaidElectricity = true)
        assertTrue(login("A").pendingCheckout.isEmpty())
    }

    @Test fun fourthSameAmountBillCanBeTheOnlyMatchingOrder() = runBlocking {
        val session = start()
        val records = JSONArray()
        for (id in listOf("one", "two", "three", "bill")) {
            records.put(JSONObject().put("TURNOVERID", id).put("TRANAMT", 54))
        }
        val result = requireNotNull(PendingPayment.capture(session)).reconcile(session) { path, params, _ ->
            when {
                path.endsWith("/personal_data") -> response()
                path.endsWith("/app_account") -> JSONObject().put("accountList", records)
                else -> detail(params.getValue("turnoverid"), "02")
            }
        }
        assertEquals(PaymentState.ENTRY_FAILED, result?.state)
    }

    @Test fun campusCardPaymentStillCompletesWithoutLookingUpElectricity() {
        val session = start()
        session.clearPending()
        assertTrue(session.beginPayment("A", "card", 5400))
        val checkout = "https://ykt.ujs.edu.cn/payment/?orderid=target&token=example-token"
        assertTrue(session.recordPaymentRoute(checkout, "target"))
        assertFalse(session.recordPaymentRoute(checkout.replace("target", "other"), "other"))
        assertEquals(checkout, session.pendingCheckout)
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
