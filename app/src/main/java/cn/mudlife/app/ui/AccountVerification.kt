package cn.mudlife.app.ui

import kotlinx.coroutines.CancellationException

internal enum class AccountVerification { IDLE, CHECKING, UNAVAILABLE }

internal fun accountVerificationLabel(connected: Boolean, expired: Boolean, verification: AccountVerification): String =
    when {
        expired -> "已过期 · 重新登录"
        !connected -> "去登录"
        verification == AccountVerification.CHECKING -> "正在验证"
        verification == AccountVerification.UNAVAILABLE -> "暂无法验证"
        else -> "已登录"
    }

internal suspend fun verifyAccount(
    status: (AccountVerification) -> Unit,
    onFailure: (Exception) -> Unit = {},
    request: suspend () -> Boolean
) {
    status(AccountVerification.CHECKING)
    try {
        status(if (request()) AccountVerification.IDLE else AccountVerification.UNAVAILABLE)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        status(AccountVerification.UNAVAILABLE)
        onFailure(error)
    }
}
