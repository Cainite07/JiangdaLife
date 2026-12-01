package cn.mudlife.app.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cn.mudlife.app.BuildConfig
import cn.mudlife.app.utils.UpdateDownloadProgress
import cn.mudlife.app.utils.UpdateInfo
import cn.mudlife.app.utils.UpdateManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class AppUpdateState(
    private val scope: CoroutineScope,
    private val notify: (String) -> Unit,
    private val fetchManifest: suspend () -> Result<UpdateInfo> = { UpdateManager.checkUpdate() }
) {
    var isCheckingUpdate by mutableStateOf(false)
        private set
    var updateInfo by mutableStateOf<UpdateInfo?>(null)
        private set
    var showUpdateDialog by mutableStateOf(false)
        private set
    var isDownloadingUpdate by mutableStateOf(false)
        private set
    var updateDownload by mutableStateOf(UpdateDownloadProgress())
        private set
    var updateError by mutableStateOf<String?>(null); private set

    private var checkedAtStartup = false
    private var manualUpdateRequested = false

    fun checkUpdateOnStartup() {
        if (checkedAtStartup) return
        checkedAtStartup = true
        checkUpdate()
    }

    fun checkUpdate(isManual: Boolean = false) {
        if (isManual && updateInfo != null) {
            showUpdateDialog = true
            return
        }
        if (isManual) manualUpdateRequested = true
        if (isCheckingUpdate) return
        isCheckingUpdate = true
        scope.launch {
            try {
                val result = fetchManifest()
                val info = result.getOrNull()
                if (info?.hasUpdate == true) {
                    updateInfo = info
                    if (manualUpdateRequested) showUpdateDialog = true
                } else if (manualUpdateRequested && info != null) {
                    notify(if (info.versionCode < BuildConfig.VERSION_CODE)
                        "当前安装版高于已发布版本" else "当前已是最新版本")
                } else if (manualUpdateRequested) {
                    notify("检测更新失败，请检查网络后重试")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (manualUpdateRequested) notify("检测更新失败，请稍后重试")
            } finally {
                isCheckingUpdate = false
                manualUpdateRequested = false
            }
        }
    }

    fun closeUpdateDialog() {
        if (!isDownloadingUpdate) {
            showUpdateDialog = false
        }
    }

    fun startDownloadUpdate(context: Context) {
        val info = updateInfo ?: return
        if (isDownloadingUpdate) return
        isDownloadingUpdate = true
        scope.launch {
            updateDownload = UpdateDownloadProgress()
            updateError = null
            try {
                val result = UpdateManager.downloadApk(context, info) { progress ->
                    updateDownload = progress
                }
                if (result.isSuccess) {
                    val file = result.getOrNull()
                    if (file != null) {
                        UpdateManager.installApk(context, file).fold(
                            onSuccess = { showUpdateDialog = false },
                            onFailure = { updateError = it.message ?: "无法打开安装器，请稍后重试" }
                        )
                    } else {
                        updateError = "安装包解析异常"
                    }
                } else {
                    updateError = result.exceptionOrNull()?.message ?: "安装包下载失败，请稍后重试"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                updateError = "下载更新异常，请稍后重试"
            } finally {
                isDownloadingUpdate = false
            }
        }
    }
}
