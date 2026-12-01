package cn.mudlife.app.api

import cn.mudlife.app.model.isExplicitSessionExpiry
import cn.mudlife.app.utils.PrefsHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

internal class DeviceSessionExpired : CancellationException("Device session expired")

internal object DeviceSession {
    private val expiry = MutableStateFlow(0L)
    val expirations = expiry.asStateFlow()

    fun isExpired(status: Int): Boolean = status == 401

    fun isExpired(success: Boolean, code: Int, vararg messages: String?): Boolean =
        !success && (code == 401 || messages.any(::isExplicitSessionExpiry))

    suspend fun expire(session: PrefsHelper.LifeSession?) {
        if (session == null) return
        withContext(Dispatchers.Main.immediate) {
            if (PrefsHelper.expireLifeSession(session)) {
                NetworkModule.clearAuth()
                expiry.value++
            }
        }
    }
}
