package cn.mudlife.app.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cn.mudlife.app.api.QzhqNetwork
import cn.mudlife.app.model.BathCode
import cn.mudlife.app.model.QzhqLoginData
import cn.mudlife.app.model.QzhqProject
import cn.mudlife.app.model.QzhqResponse
import cn.mudlife.app.model.QzhqUseCodeData
import cn.mudlife.app.utils.AccountRequests
import cn.mudlife.app.utils.PrefsHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal class LogisticsState(private val scope: CoroutineScope, private val notify: (String) -> Unit) {
    private val bathRequests = AccountRequests(scope) {
        listOf(PrefsHelper.qzhqLoginCode.takeIf { PrefsHelper.isQzhqLoggedIn }.orEmpty(),
            PrefsHelper.qzhqPhone.ifEmpty { PrefsHelper.telephone })
    }
    private var bathLoginJob: Job? = null

    var accountVerification by mutableStateOf(AccountVerification.IDLE)
        private set

    var qzhqUseCodeData by mutableStateOf<QzhqUseCodeData?>(null)
        private set
    var qzhqSessionExpired by mutableStateOf(PrefsHelper.qzhqSessionExpired)
        private set
    var isQzhqLoggedIn by mutableStateOf(PrefsHelper.isQzhqLoggedIn)
        private set
    var qzhqLoading by mutableStateOf(false)
        private set
    var qzhqCodeError by mutableStateOf<String?>(null)
        private set
    var qzhqProjectId by mutableStateOf(PrefsHelper.qzhqProjectId)
        private set
    var qzhqProjects by mutableStateOf<List<QzhqProject>>(emptyList())
        private set
    var qzhqProjectsError by mutableStateOf(false)
        private set
    var qzhqPrefix by mutableStateOf("")
        private set

    fun rememberQzhqPrefix(value: String) {
        if (!isQzhqLoggedIn || qzhqUseCodeData?.isSet != true || !BathCode.isPrefix(value)) return
        if (PrefsHelper.saveBathPrefix(qzhqProjectId, value)) qzhqPrefix = value
        else notify("前五位保存失败，请重试")
    }

    // ── 后勤洗浴使用码控制 (江大专区) ──
    private var bathCodeJob: Job? = null
    private var bathProjectsJob: Job? = null
    private var bathCheckedAt = 0L

    init {
        scope.launch {
            QzhqNetwork.invalidSessions.collect { token ->
                if (token.isNotBlank() && token == PrefsHelper.qzhqLoginCode && PrefsHelper.qzhqSessionExpired) {
                    qzhqSessionExpired = true
                    isQzhqLoggedIn = false
                    resetBathSelection()
                }
            }
        }
    }

    fun validateQzhqSession(force: Boolean = false) {
        if (!PrefsHelper.isQzhqLoggedIn || bathCodeJob?.isActive == true) return
        val now = SystemClock.elapsedRealtime()
        if (!force && bathCheckedAt != 0L && now - bathCheckedAt < 60_000L) return
        bathCheckedAt = now
        loadQzhqUseCode()
    }

    fun logoutQzhq() {
        bathLoginJob?.cancel()
        QzhqNetwork.clearLogin()
        isQzhqLoggedIn = false
        qzhqSessionExpired = false
        resetBathSelection()
    }

    private fun resetBathSelection() {
        bathRequests.invalidate()
        accountVerification = AccountVerification.IDLE
        bathCheckedAt = 0L
        qzhqProjectId = PrefsHelper.qzhqProjectId
        qzhqProjects = emptyList()
        qzhqProjectsError = false
        qzhqLoading = false
        qzhqUseCodeData = null
        qzhqPrefix = ""
        qzhqCodeError = null
    }

    fun loadQzhqProjects() {
        if (!isQzhqLoggedIn || qzhqProjects.isNotEmpty() || bathProjectsJob?.isActive == true) return
        val homeProject = PrefsHelper.qzhqProjectId
        qzhqProjectsError = false
        bathProjectsJob = bathRequests.launch {
            try {
                val response = request { QzhqNetwork.getProjectGroup(homeProject) }
                qzhqProjects = if (response.isSuccess) response.data.orEmpty()
                    .filter { it.id > 0 && it.label.isNotBlank() }.distinctBy { it.id } else emptyList()
                qzhqProjectsError = qzhqProjects.isEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                qzhqProjectsError = true
            }
        }
    }

    fun selectQzhqProject(projectId: String) {
        if (!isQzhqLoggedIn || qzhqLoading || projectId == qzhqProjectId ||
            qzhqProjects.none { it.id.toString() == projectId }) return
        qzhqProjectId = projectId
        qzhqUseCodeData = null
        qzhqPrefix = ""
        loadQzhqUseCode()
    }

    fun loadQzhqUseCode(): Job {
        if (!isQzhqLoggedIn) return Job().apply { complete() }
        return runBathCodeRequest { phone, loginCode, projectId ->
            refreshBathCode(phone, loginCode, projectId)
        }
    }

    fun toggleQzhqStatus(newStatus: Int) {
        if (!isQzhqLoggedIn || qzhqLoading || qzhqUseCodeData?.isSet != true) return
        runBathCodeRequest { phone, loginCode, projectId ->
            val response = request { QzhqNetwork.updateUseCodeStatus(newStatus, phone, loginCode, projectId) }
            if (response.isSuccess) {
                qzhqUseCodeData = qzhqUseCodeData?.copy(useCodeStatus = newStatus)
                notify(if (newStatus == 1) "洗澡码已开启" else "洗澡码已关闭")
            } else {
                notify(response.message.ifEmpty { "操作失败" })
            }
        }
    }

    fun setQzhqUseCode(newCode5: String, onComplete: (Boolean, String) -> Unit) {
        if (!isQzhqLoggedIn || qzhqLoading || qzhqUseCodeData == null || qzhqCodeError != null) return
        runBathCodeRequest { phone, loginCode, projectId ->
            val response = try {
                request { QzhqNetwork.setUseCode(newCode5, phone, loginCode, projectId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                PrefsHelper.forgetBathPrefix(projectId)
                qzhqUseCodeData = null
                qzhqPrefix = ""
                refreshBathCode(phone, loginCode, projectId)
                onComplete(false, "暂未确认提交结果，请核对该区使用码")
                return@runBathCodeRequest
            }
            if (!response.isSuccess) {
                onComplete(false, response.message.ifEmpty { "设置失败" })
                return@runBathCodeRequest
            }
            PrefsHelper.saveBathPrefix(projectId, newCode5)
            qzhqUseCodeData = null
            qzhqPrefix = ""
            val synced = refreshBathCode(phone, loginCode, projectId, newCode5)
            val message = if (synced) "使用码已保存" else "提交成功，暂未确认使用码"
            notify(message)
            onComplete(true, message)
        }
    }

    private fun runBathCodeRequest(
        block: suspend AccountRequests.Request.(String, String, String) -> Unit
    ): Job {
        bathCodeJob?.takeIf { it.isActive }?.let { return it }
        val phone = PrefsHelper.qzhqPhone.ifEmpty { PrefsHelper.telephone }
        val loginCode = PrefsHelper.qzhqLoginCode
        val projectId = qzhqProjectId
        qzhqLoading = true
        return bathRequests.launch {
            try {
                block(phone, loginCode, projectId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notify("网络请求失败，请重试")
            } finally {
                if (isCurrent) qzhqLoading = false
            }
        }.also { bathCodeJob = it }
    }

    private suspend fun AccountRequests.Request.refreshBathCode(
        phone: String, loginCode: String, projectId: String, submittedPrefix: String? = null
    ): Boolean {
        qzhqCodeError = null
        accountVerification = AccountVerification.CHECKING
        val response = try {
            request { QzhqNetwork.getUseCode(phone, loginCode, projectId) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            accountVerification = AccountVerification.UNAVAILABLE
            qzhqUseCodeData = null
            qzhqCodeError = "使用码暂时无法加载"
            return false
        }
        accountVerification = if (response.isSuccess) AccountVerification.IDLE else AccountVerification.UNAVAILABLE
        val data = response.data
        if (!response.isSuccess || data == null) {
            qzhqUseCodeData = null
            qzhqCodeError = response.message.ifBlank { "使用码暂时无法加载" }
            return false
        }
        if (submittedPrefix != null && BathCode.complete(data.randomCode, submittedPrefix)
                ?.startsWith(submittedPrefix) != true) {
            qzhqCodeError = "暂未确认新使用码"
            return false
        }
        data.randomCode?.takeIf { it.matches(Regex("[0-9]{8}")) }
            ?.let { PrefsHelper.saveBathPrefix(projectId, it.take(5)) }
        qzhqPrefix = if (data.isSet) submittedPrefix ?: PrefsHelper.bathPrefix(projectId) else ""
        qzhqUseCodeData = data
        return true
    }

    fun loginQzhq(phone: String, passwordRaw: String, onComplete: (Boolean, String) -> Unit) =
        login(phone, "登录失败，请核对手机号或密码", onComplete) { QzhqNetwork.login(phone, passwordRaw) }

    fun smsLoginQzhq(phone: String, smsCode: String, onComplete: (Boolean, String) -> Unit) =
        login(phone, "登录失败，请核对手机号或验证码", onComplete) { QzhqNetwork.smsLogin(phone, smsCode) }

    private fun login(
        phone: String,
        failureMessage: String,
        onComplete: (Boolean, String) -> Unit,
        request: suspend () -> QzhqResponse<QzhqLoginData>
    ) {
        bathLoginJob?.cancel()
        bathLoginJob = scope.launch {
            try {
                val response = request()
                ensureActive()
                if (response.isSuccess && response.data != null) {
                    QzhqNetwork.acceptLogin(phone, response.data)
                    resetBathSelection()
                    isQzhqLoggedIn = true
                    qzhqSessionExpired = false
                    loadQzhqUseCode()
                    loadQzhqProjects()
                    notify("趣智后勤热水已登录")
                    onComplete(true, "登录成功")
                } else {
                    val message = response.message.ifEmpty { failureMessage }
                    notify(message)
                    onComplete(false, message)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = "登录未完成：" + (error.message ?: "请重试")
                notify(message)
                onComplete(false, message)
            }
        }
    }

    fun sendQzhqSmsCode(phone: String, onComplete: (Boolean, String) -> Unit) {
        scope.launch {
            try {
                val resp = QzhqNetwork.sendVerifyCode(phone)
                if (resp.isSuccess) {
                    notify("验证码已发送")
                    onComplete(true, "验证码已发送")
                } else {
                    val msg = resp.message.ifEmpty { "发送失败，请稍后重试" }
                    notify(msg)
                    onComplete(false, msg)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                val msg = "网络异常：${e.message ?: "连接失败"}"
                notify(msg)
                onComplete(false, msg)
            }
        }
    }

}
