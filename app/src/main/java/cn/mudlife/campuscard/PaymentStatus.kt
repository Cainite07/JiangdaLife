package cn.mudlife.campuscard

import kotlinx.coroutines.delay
import org.json.JSONObject

enum class PaymentState { PAID, AWAITING, TIMED_OUT, UNKNOWN, ENTRY_PENDING, ENTRY_FAILED, CREDITED }

data class PaymentResult(val state: PaymentState, val reason: String = "") {
    val confirmed get() = state == PaymentState.PAID || state == PaymentState.CREDITED
    val message get() = PaymentPolicy.message(state) + if (state == PaymentState.ENTRY_FAILED && reason.isNotBlank()) "\n学校反馈：$reason" else ""
}

object PaymentPolicy {
    fun state(status: Int, expectedFen: Long, returnedYuan: String): PaymentState {
        if (expectedFen <= 0 || Money.parseYuan(returnedYuan) != expectedFen) return PaymentState.UNKNOWN
        return when (status) { 1 -> PaymentState.PAID; 0 -> PaymentState.AWAITING; 2 -> PaymentState.TIMED_OUT; else -> PaymentState.UNKNOWN }
    }

    fun message(state: PaymentState) = when (state) {
        PaymentState.PAID -> "学校确认支付成功"
        PaymentState.AWAITING -> "尚未确认支付，原订单已保留"
        PaymentState.TIMED_OUT -> "订单已超时，付款状态仍需核对"
        PaymentState.UNKNOWN -> "暂未查到可确认的支付结果，原订单已保留"
        PaymentState.ENTRY_PENDING -> "已支付，电费入账待确认。请稍后核对原订单，勿重复充值。"
        PaymentState.ENTRY_FAILED -> "已支付，但电费入账失败。请勿重复充值，请联系学校一卡通核对补电或退款。"
        PaymentState.CREDITED -> "支付成功，电费已入账"
    }
}

class PendingPayment private constructor(val checkout: String, val orderId: String, val kind: String, val fen: Long, private val account: String) {
    fun matches(session: SessionStore) = session.ownsPendingPayment && account == session.paymentAccount &&
        checkout == session.pendingCheckout && orderId == session.pendingOrderId && kind == session.pendingKind && fen == session.pendingFen

    companion object {
        fun capture(session: SessionStore): PendingPayment? {
            if (!session.ownsPendingPayment) return null
            val checkout = session.pendingCheckout
            if (checkout.isBlank() || session.pendingFen <= 0) return null
            if (session.pendingKind == "electric") {
                if (!session.pendingOrderId.matches(Regex("[A-Za-z0-9_-]{1,200}"))) return null
            } else {
                val reference = Navigation.checkoutReference(checkout) ?: return null
                if (session.pendingOrderId.isNotBlank() && session.pendingOrderId != reference.orderId) return null
            }
            return PendingPayment(checkout, session.pendingOrderId, session.pendingKind, session.pendingFen, session.paymentAccount)
        }
    }
}

internal suspend fun SchoolApi.reconcilePayment(session: SessionStore, payment: PendingPayment) =
    payment.reconcile(session) { path, params, bearer -> get(path, params, bearerOverride = bearer) }

internal typealias PaymentQuery = suspend (String, Map<String, String>, String?) -> JSONObject

// Both the checkout screen and foreground recovery must use the same completion rules.
internal suspend fun PendingPayment.reconcile(session: SessionStore, query: PaymentQuery): PaymentResult? {
    if (!matches(session)) return null
    val reference = if (kind == "electric") null else Navigation.checkoutReference(checkout)
    val id = reference?.orderId ?: orderId
    if (!id.matches(Regex("[A-Za-z0-9_-]{1,200}"))) return PaymentResult(PaymentState.UNKNOWN)
    var result = session.pendingElectricEntry
    if (result == null) {
        for (wait in listOf(0L, 1500L, 3000L, 5000L)) {
            delay(wait)
            if (!matches(session)) return null
            val response = try {
                query("/charge/order/personal_data", mapOf("orderid" to id), reference?.token)
            } catch (e: LoginExpired) {
                if (reference != null) throw SchoolFailure("原订单查询凭证已失效，订单记录已保留") else throw e
            }
            if (!matches(session)) return null
            val order = response.optJSONArray("orderList").objects().singleOrNull { it.clean("orderid") == id }
                ?: return PaymentResult(PaymentState.UNKNOWN)
            val state = PaymentPolicy.state(order.clean("status").toIntOrNull() ?: -1, fen, order.clean("tranamt"))
            result = PaymentResult(state)
            if (state != PaymentState.AWAITING) break
        }
        if (kind == "electric" && result?.state == PaymentState.PAID) {
            // Persist the debit before another network call, including if the activity is stopped.
            result = PaymentResult(PaymentState.ENTRY_PENDING)
            session.saveElectricEntry(this, result)
        }
    }
    if (kind == "electric" && session.pendingElectricEntry != null) {
        val entry = electricEntry(session, query)
        if (!matches(session)) return null
        if (entry != null) {
            if (entry.state == PaymentState.ENTRY_FAILED) {
                session.saveElectricEntry(this, entry)
                result = session.pendingElectricEntry
            } else result = entry
        }
    }
    if (!matches(session)) return null
    if (result?.confirmed == true) session.clearPending()
    return result
}

private suspend fun PendingPayment.electricEntry(session: SessionStore, query: PaymentQuery): PaymentResult? {
    val bills = query("/charge/turnover/app_account", mapOf("feeitemid" to "408", "app_page" to "1", "app_row" to "10"), null)
    // The list may omit ORDERID. Amount selects candidates only, never the final result.
    val candidates = bills.optJSONArray("accountList").objects().filter {
        val id = it.clean("ORDERID")
        if (id.isNotBlank()) id == orderId else Money.parseYuan(it.clean("TRANAMT").ifBlank { it.clean("AMOUNT") }) == fen
    }.sortedByDescending { it.clean("ORDERID") == orderId }
    for (bill in candidates.distinctBy { it.clean("TURNOVERID") }) {
        if (!matches(session)) return null
        val turnover = bill.clean("TURNOVERID")
        if (!turnover.matches(Regex("[A-Za-z0-9_-]{1,200}"))) continue
        val detail = query("/charge/turnover/appAccountDetail", mapOf("turnoverid" to turnover), null)
            .optJSONObject("turnoverBean") ?: continue
        val order = detail.optJSONObject("orderBean") ?: continue
        val feeItem = detail.clean("feeitemid").ifBlank { detail.optJSONObject("feeitemBean")?.clean("feeitemid").orEmpty() }
        if ((feeItem.isNotBlank() && feeItem != "408") || detail.clean("turnoverid") != turnover ||
            order.clean("orderid") != orderId || Money.parseYuan(detail.clean("tranamt")) != fen) continue
        // Only the second character of the order flag is the electricity posting status.
        return when (order.clean("flag").getOrNull(1)) {
            '1' -> PaymentResult(PaymentState.CREDITED)
            '2' -> {
                val reason = order.clean("entryMsg").replace(Regex("<[^>]*>"), " ").trim()
                    .takeUnless { it.isBlank() || it == "入账失败" || it.contains("http", true) || it.contains("token", true) }
                    .orEmpty().take(160)
                PaymentResult(PaymentState.ENTRY_FAILED, reason)
            }
            else -> null
        }
    }
    return null
}
