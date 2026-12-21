package cn.mudlife.app.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.mudlife.app.api.DeviceSession
import cn.mudlife.app.api.NetworkModule
import cn.mudlife.app.api.closeOrderSafe
import cn.mudlife.app.api.downRateSafe
import cn.mudlife.app.api.getUserProjectsSafe
import cn.mudlife.app.api.getDeviceInfoSafe
import cn.mudlife.app.api.getUseCodeSafe
import cn.mudlife.app.api.setUseCodeSafe
import cn.mudlife.app.api.updateUseCodeStatusSafe
import cn.mudlife.app.api.generateUseCodeSafe
import cn.mudlife.app.api.getWalletSafe
import cn.mudlife.app.api.queryUsingSafe
import cn.mudlife.app.model.ActiveOrder
import cn.mudlife.app.model.UseCodeData
import cn.mudlife.app.model.DeviceInfo
import cn.mudlife.app.model.WalletData
import cn.mudlife.app.model.OrderVerification
import cn.mudlife.app.data.monitorDeviceOrder
import cn.mudlife.app.data.queryDeviceSettlement
import cn.mudlife.app.model.verifyOrder
import cn.mudlife.app.utils.PrefsHelper
import kotlinx.coroutines.Job
import cn.mudlife.app.data.DeviceCommands
import kotlinx.coroutines.joinAll
import cn.mudlife.app.utils.AccountRequests
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlin.math.abs

class MainViewModel(
    private val deviceService: cn.mudlife.app.api.QzxyService = NetworkModule.apiService,
    private val queryOrderStatus: suspend (ActiveOrder) -> cn.mudlife.app.model.BaseResponse<cn.mudlife.app.model.OrderStatus> = { order ->
        NetworkModule.apiService.queryUsingSafe(snCode = order.snCode,
            auth = NetworkModule.authFields(overrideProjectId = order.projectId))
    }
) : ViewModel() {

    var walletInfo by mutableStateOf<WalletData?>(null)
    private var walletJob: Job? = null
    internal var accountVerification by mutableStateOf(AccountVerification.IDLE)
        private set
    private var lastWalletOwner: String? = null
    private var lastWalletRequestAt = 0L

    var isShowering by mutableStateOf(false)
    var isStartingShower by mutableStateOf(false)
        private set
    var startSubmitted by mutableStateOf(false)
        private set
    var isSwitchingWater by mutableStateOf(false)
        private set
    var isStopping by mutableStateOf(false)
    var showerSnCode by mutableStateOf<String?>(null)
    var currentOrderNo by mutableStateOf<String?>(null)
    var showerElapsedSec by mutableStateOf(0)
    var autoDisConSec by mutableStateOf(0)
    var showerError by mutableStateOf<String?>(null)
    var isOwner by mutableStateOf(true)

    // 自动关停确认弹窗
    var showAutoCloseDialog by mutableStateOf(false)
    var autoCloseDeviceName by mutableStateOf("")
    var autoCloseElapsed by mutableStateOf(0)
    var autoCloseConsumed by mutableStateOf<Double?>(null)
    var autoCloseLoading by mutableStateOf(false)

    var toastMessage by mutableStateOf<String?>(null)
    var kickedOut by mutableStateOf(false)

    var selectedDevice by mutableStateOf<DeviceInfo?>(null)
    var showDeviceDetail by mutableStateOf(false)

    var lastDeviceName by mutableStateOf("")
    var lastDeviceMac by mutableStateOf("")
    var lastDeviceSnCode by mutableStateOf("")
    var lastDeviceEmoji by mutableStateOf("🚰")

    // 常用饮水机列表
    var recentDevices by mutableStateOf<List<cn.mudlife.app.model.RecentDevice>>(emptyList())

    val activeOrders = mutableStateListOf<ActiveOrder>()
    val unverifiedOrders = mutableStateListOf<ActiveOrder>()
    var isVerifyingOrders by mutableStateOf(false)
        private set
    private var managersInitialized = false
    private var orderVerificationJob: Job? = null
    private var accountGeneration = 0L
    private val lifeRequests = AccountRequests(viewModelScope) { listOf(PrefsHelper.loginCode, PrefsHelper.userId) }
    internal val deviceBills = DeviceBillStore(viewModelScope)
    private var refreshJob: Job? = null
    private var refreshGeneration = 0L
    var isRefreshing by mutableStateOf(false); private set
    private var activeDeviceSnCodes by mutableStateOf(emptySet<String>())
    private var timerJob: Job? = null
    private var deviceLookupJob: Job? = null
    private var startDeviceJob: Job? = null
    private var stopDeviceJob: Job? = null
    private var settlementJob: Job? = null
    private var deviceSessionGeneration = 0
    private var deviceForeground = true
    private var sessionDevice: DeviceInfo? = null

    fun setDeviceForeground(foreground: Boolean) {
        if (deviceForeground == foreground) return
        deviceForeground = foreground
        val snCode = showerSnCode ?: return
        val device = sessionDevice ?: return
        if (isShowering && !isStopping && !showAutoCloseDialog) {
            monitorDevice(snCode, device, immediate = foreground)
        }
    }
    private var probeJob: Job? = null

    var useCodeData by mutableStateOf<UseCodeData?>(
        if (PrefsHelper.useCode.isNotEmpty()) {
            UseCodeData(
                useCode = PrefsHelper.useCode,
                useCodeStatus = if (PrefsHelper.useCodeStatus) 1 else 0
            )
        } else null
    )
    // ── 吹风机使用码 20 次抽选架构 ──
    var candidateUseCode by mutableStateOf("")
    var remainUseCodeTimes by mutableStateOf(20)
    var isRollingUseCode by mutableStateOf(false)
    var showDryerCodeModal by mutableStateOf(false)

    internal val updates = AppUpdateState(viewModelScope, notify = { toastMessage = it })

    internal val logistics = LogisticsState(viewModelScope) { toastMessage = it }

    fun initManagers() {
        if (managersInitialized) return
        managersInitialized = true
        syncProjectAccounts()

        lastDeviceName = PrefsHelper.lastDeviceName
        lastDeviceMac = PrefsHelper.lastDeviceMac
        lastDeviceSnCode = PrefsHelper.lastDeviceSnCode
        lastDeviceEmoji = PrefsHelper.lastDeviceEmoji

        // Cached orders stay unverified until the server confirms their current state.
        val saved = PrefsHelper.getActiveOrders()
        activeOrders.clear()
        unverifiedOrders.clear()
        unverifiedOrders.addAll(saved)
        recentDevices = PrefsHelper.getRecentDevices()

        if (saved.isNotEmpty()) {
            cleanInactiveOrders()
        }
    }

    fun cleanInactiveOrders() {
        if (orderVerificationJob?.isActive == true) return
        val generation = accountGeneration
        orderVerificationJob = viewModelScope.launch {
            isVerifyingOrders = true
            val current = (activeOrders.toList() + unverifiedOrders.toList()).distinctBy { it.snCode }
            try {
                current.forEach { order ->
                    try {
                        var q = queryOrderStatus(order)
                        if (verifyOrder(q, order.orderNo) == OrderVerification.ENDED) {
                            delay(500)
                            q = queryOrderStatus(order)
                        }
                        // Ignore results from a previous login or an order replaced while awaiting HTTP.
                        if (generation != accountGeneration) return@launch
                        if (order !in activeOrders && order !in unverifiedOrders) return@forEach
                        if (PrefsHelper.getActiveOrders().firstOrNull { it.snCode == order.snCode } != order) return@forEach
                        if (DeviceCommands.isBusy(order.snCode) ||
                            (isStartingShower || isShowering) && showerSnCode == order.snCode) return@forEach
                        when (verifyOrder(q, order.orderNo)) {
                            OrderVerification.ACTIVE -> {
                                unverifiedOrders.remove(order)
                                if (activeOrders.none { it.snCode == order.snCode }) {
                                    activeOrders.add(order.copy(orderNo = q.data?.orderNo ?: order.orderNo))
                                }
                                activeDeviceSnCodes += order.snCode
                                saveOrder(order.snCode)
                            }
                            OrderVerification.ENDED -> clearActiveRecord(order.snCode)
                            OrderVerification.UNKNOWN -> Unit
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {}
                }
            } finally {
                if (generation == accountGeneration) isVerifyingOrders = false
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        orderVerificationJob?.cancel()
        timerJob?.cancel(); probeJob?.cancel()
    }

    // ── 扫码绑定 ──
    fun scanBind(snCode: String) {
        if (isShowering || startDeviceJob?.isActive == true) return
        deviceLookupJob?.cancel()
        deviceLookupJob = lifeRequests.launch {
            try {
                val resp = request { NetworkModule.apiService.getDeviceInfoSafe(snCode) }
                if (resp.success && resp.data != null) {
                    val info = resp.data
                    // 保存为常用设备
                    val waterType = if (info.snCode.contains(",G,") || info.displayName.contains("冷")) "冷水"
                                    else if (info.snCode.contains(",M,") || info.displayName.contains("热")) "热水"
                                    else "直饮水"
                    val recentDev = cn.mudlife.app.model.RecentDevice(
                        name = info.displayName,
                        mac = info.macAddress,
                        snCode = info.snCode,
                        emoji = info.typeEmoji,
                        waterType = waterType,
                        projectId = info.projectId?.toString()
                    )
                    PrefsHelper.addRecentDevice(recentDev)
                    recentDevices = PrefsHelper.getRecentDevices()
                    // 弹出设备详情
                    isOwner = true
                    selectedDevice = info; showDeviceDetail = true
                    refreshDeviceStatus(info.snCode, info.projectId?.toString())
                } else {
                    toastMessage = resp.displayMessage ?: "未找到该设备"
                }
            } catch (cancelled: CancellationException) { throw cancelled } catch (e: Exception) {
                val msg = e.message ?: ""
                toastMessage = if (msg.contains("Unable to resolve host", ignoreCase = true) ||
                    msg.contains("No address associated", ignoreCase = true) ||
                    msg.contains("Network is unreachable", ignoreCase = true) ||
                    msg.contains("Failed to connect", ignoreCase = true)) {
                    "网络连接失败，请检查网络设置"
                } else {
                    "查询设备失败"
                }
            }
        }
    }

    private suspend fun refreshDeviceStatus(snCode: String, overrideProjectId: String? = null) {
        val owner = PrefsHelper.loginCode
        val generation = accountGeneration
        try {
            val pid = overrideProjectId ?: selectedDevice?.projectId?.toString()?.takeIf { it.isNotBlank() && it != "0" && it != "null" }
            val q = NetworkModule.apiService.queryUsingSafe(snCode = snCode, auth = NetworkModule.authFields(overrideProjectId = pid))
            if (owner != PrefsHelper.loginCode || generation != accountGeneration || selectedDevice?.snCode != snCode || DeviceCommands.isBusy(snCode)) return
            if (q.errorCode == 307 || (q.success && q.data?.orderNo != null)) {
                activeDeviceSnCodes += snCode
                isOwner = q.data?.isOwner == true
                // 只有自己的订单才加入 activeOrders
                if (isOwner && verifyOrder(q) == OrderVerification.ACTIVE && activeOrders.none { it.snCode == snCode }) {
                    val orderNo = q.data?.orderNo ?: ""
                    val deviceInfo = selectedDevice
                    if (deviceInfo != null) {
                        activeOrders.add(ActiveOrder(snCode, orderNo, deviceInfo.displayName, deviceInfo.macAddress, deviceInfo.typeEmoji, deviceInfo.withholdMoney, projectId = pid))
                        saveOrder(snCode)
                    }
                }
            } else if (q.success && q.data == null) {
                activeDeviceSnCodes -= snCode
                isOwner = true
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {}
    }

    fun viewActiveOrder(order: ActiveOrder) {
        if (isStartingShower || isShowering || isStopping) return
        val mac = order.deviceMac.ifBlank { order.snCode }
        deviceLookupJob?.cancel()
        deviceLookupJob = lifeRequests.launch {
            try {
                val resp = request { NetworkModule.apiService.getDeviceInfoSafe(mac) }
                if (resp.success && resp.data?.snCode == order.snCode) {
                    selectedDevice = resp.data; startShower(order)
                } else {
                    toastMessage = "获取设备信息失败"
                }
            } catch (cancelled: CancellationException) { throw cancelled } catch (e: Exception) {
                toastMessage = "获取设备信息失败"
            }
        }
    }

    fun startRecentDevice(dev: cn.mudlife.app.model.RecentDevice) {
        if (kickedOut || isStartingShower || isShowering || isStopping ||
            deviceLookupJob?.isActive == true || startDeviceJob?.isActive == true) return
        lastDeviceSnCode = dev.snCode
        lastDeviceMac = dev.mac
        lastDeviceName = dev.name
        lastDeviceEmoji = dev.emoji
        deviceLookupJob = lifeRequests.launch {
            try {
                val resp = request {
                    val exact = NetworkModule.apiService.getDeviceInfoSafe(dev.snCode)
                    if ((!exact.success || exact.data?.snCode != dev.snCode) && dev.mac.isNotBlank() && dev.mac != dev.snCode)
                        NetworkModule.apiService.getDeviceInfoSafe(dev.mac)
                    else exact
                }
                if (resp.success && resp.data != null && resp.data.snCode == dev.snCode) {
                    val info = resp.data
                    if (!info.isDrinkingWater) {
                        toastMessage = "无法确认是饮水机，请重新扫码"
                        return@launch
                    }
                    selectedDevice = if (info.projectId == null && dev.projectId != null) {
                        info.copy(projectId = dev.projectId.toIntOrNull())
                    } else info
                    startShower()
                } else {
                    toastMessage = resp.displayMessage ?: "获取饮水机信息失败"
                }
            } catch (cancelled: CancellationException) { throw cancelled } catch (e: Exception) {
                toastMessage = "网络连接失败，请重试"
            }
        }
    }

    internal fun moveRecentDrinkingDevice(snCode: String, targetSnCode: String) {
        recentDevices = PrefsHelper.moveRecentDevice(snCode, targetSnCode)
    }

    fun deleteRecentDrinkingDevice(snCode: String) {
        PrefsHelper.deleteRecentDevice(snCode)
        recentDevices = PrefsHelper.getRecentDevices()
    }

    // ════════════════════════════════════════════
    fun dismissDeviceStart(timedOut: Boolean = false) {
        if (!isStartingShower) return
        isStartingShower = false
        if (!startSubmitted) {
            // A rejected switch exits its wait via canSwitch and clears the saved attempt.
            if (!isSwitchingWater) startDeviceJob?.cancel()
            if (timedOut) toastMessage = "设备查询超时"
        } else if (timedOut) toastMessage = "正在核对出水状态"
    }

    fun startShower(resuming: ActiveOrder? = null, allowNewOrder: Boolean = resuming == null) {
        if (kickedOut || isStartingShower || isShowering || isStopping || startDeviceJob?.isActive == true) return
        val device = selectedDevice ?: return
        val snCode = device.snCode
        if (snCode.isNullOrBlank()) {
            showerError = "设备信息不完整"
            toastMessage = "设备信息不完整"
            return
        }

        if (!DeviceCommands.acquire(snCode)) { toastMessage = "该设备正在处理，请稍候"; return }
        isStartingShower = true
        startSubmitted = false
        isSwitchingWater = false
        val session = ++deviceSessionGeneration
        val waterOwner = PrefsHelper.waterWidgetOwner
        val login = PrefsHelper.loginCode
        val canSwitch = { device.isDrinkingWater && allowNewOrder && isStartingShower &&
            deviceSessionGeneration == session && PrefsHelper.waterWidgetOwner == waterOwner && PrefsHelper.loginCode == login }
        val showSwitch = { startSubmitted = false; isSwitchingWater = true }
        settlementJob?.cancel()
        startDeviceJob = viewModelScope.launch {
            try {
                showerError = null
                showerSnCode = snCode
                val devPid = device.projectId?.toString()?.takeIf { it.isNotBlank() && it != "0" && it != "null" }
                // 若该项目尚未同步过 accountId，主动拉取一次多项目列表（如直饮水 3255 匹配 38184）
                if (devPid != null && NetworkModule.getAccountIdForProject(devPid) == null) {
                    try {
                        val pResp = deviceService.getUserProjectsSafe()
                        if (login != PrefsHelper.loginCode || session != deviceSessionGeneration) return@launch
                        if (pResp.success && !pResp.data.isNullOrEmpty()) {
                            val map = pResp.data.associate { it.projectId.toString() to it.accountId.toString() }
                            NetworkModule.saveProjectAccounts(login, map)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
                }
                if (devPid != null && NetworkModule.getAccountIdForProject(devPid).isNullOrBlank()) {
                    toastMessage = "尚未取得该设备项目的账户，请刷新后重试"
                    return@launch
                }
                val devAuth = NetworkModule.authFields(overrideProjectId = devPid)
                if (devAuth["loginCode"] != login) return@launch

                val existing = DeviceCommands.afterWaterStop(waterOwner, snCode, canSwitch, showSwitch) {
                    deviceService.queryUsingSafe(snCode = snCode, auth = devAuth)
                }
                if (!isStartingShower) return@launch
                val cachedOrder = resuming ?: PrefsHelper.getActiveOrders().find { it.snCode == snCode }
                val status = verifyOrder(existing, cachedOrder?.orderNo)
                if (!allowNewOrder && status == OrderVerification.ENDED) {
                    cleanInactiveOrders()
                    toastMessage = "原订单状态已变化，请刷新后核对"
                    return@launch
                }
                if (existing.data?.isOwner == false) {
                    toastMessage = "该设备正在使用中"
                    return@launch
                }
                if (status == OrderVerification.UNKNOWN) {
                    toastMessage = existing.displayMessage ?: "暂时无法确认设备或订单归属，请重试"
                    return@launch
                }
                if (status == OrderVerification.ACTIVE) {
                    val oNo = existing.data?.orderNo?.takeIf(String::isNotBlank)
                        ?: cachedOrder?.orderNo?.takeIf(String::isNotBlank)
                    unverifiedOrders.removeAll { it.snCode == snCode }
                    if (activeOrders.none { it.snCode == snCode }) {
                        activeOrders.add(ActiveOrder(snCode, oNo.orEmpty(), device.displayName, device.macAddress, device.typeEmoji, device.withholdMoney, projectId = devPid))
                    }
                    if (oNo != null) updateOrderNo(snCode, oNo)
                    saveOrder(snCode)
                    // 恢复订单：从持久化恢复自动关停剩余时间
                    val remain = PrefsHelper.getAutoDisconRemain(snCode)
                    enterShowerState(oNo, snCode, device, remain)
                    return@launch
                }

                if (!allowNewOrder) return@launch
                if (cachedOrder != null) {
                    val confirmation = deviceService.queryUsingSafe(snCode = snCode, auth = devAuth)
                    if (verifyOrder(confirmation, cachedOrder.orderNo) == OrderVerification.ENDED) clearActiveRecord(snCode)
                    toastMessage = "上次设备状态已重新查询，请核对设备后再操作"
                    return@launch
                }
                val pending = ActiveOrder(snCode, "", device.displayName, device.macAddress,
                    device.typeEmoji, device.withholdMoney, projectId = devPid)
                PrefsHelper.setStartedAt(snCode, System.currentTimeMillis())
                PrefsHelper.clearAutoDiscon(snCode)
                unverifiedOrders.removeAll { it.snCode == snCode }
                unverifiedOrders.add(pending)
                if (!saveOrder(snCode)) {
                    unverifiedOrders.remove(pending)
                    toastMessage = "无法保存订单，请检查存储后重试"
                    return@launch
                }
                val resp = DeviceCommands.afterWaterStop(waterOwner, snCode, canSwitch, showSwitch) {
                    startSubmitted = true
                    isSwitchingWater = false
                    deviceService.downRateSafe(snCode = snCode, auth = devAuth)
                }
                if (!resp.success) {
                    if (DeviceCommands.isUnfinishedWaterOrder(resp)) clearActiveRecord(snCode, onlyIfCurrent = true)
                    if (isSwitchingWater && !isStartingShower) return@launch
                    val msg = resp.displayMessage ?: "开始失败"
                    showerError = msg
                    toastMessage = "出水失败: $msg"
                    return@launch
                }

                val opened = DeviceCommands.confirmOpen(deviceService, snCode, devAuth, resp.data)
                if (opened == null) {
                    // 开阀确认失败，退出并提示
                    showerError = "开阀未确认成功，请确认设备是否已开启"
                    toastMessage = "开阀未确认，请检查水机或网络重试"
                    return@launch
                }

                unverifiedOrders.remove(pending)
                activeOrders.removeAll { it.snCode == snCode }
                activeOrders.add(pending.copy(orderNo = opened.orderNo.orEmpty()))
                saveOrder(snCode)
                enterShowerState(opened.orderNo, snCode, device, opened.autoDisconnectSeconds)

            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                val msg = e.message ?: "网络错误"
                if (!isShowering) {
                    showerError = msg
                    toastMessage = "出水异常: $msg"
                }
            } finally {
                if (deviceSessionGeneration == session) {
                    if (!isShowering) showerSnCode = null
                    isStartingShower = false
                    startSubmitted = false
                    isSwitchingWater = false
                }
            }
        }.also { it.invokeOnCompletion { DeviceCommands.release(snCode) } }
    }

    private fun updateOrderNo(snCode: String, orderNo: String) {
        val i = activeOrders.indexOfFirst { it.snCode == snCode }
        if (i >= 0 && orderNo.isNotEmpty() &&
            PrefsHelper.getActiveOrders().firstOrNull { it.snCode == snCode } == activeOrders[i]
        ) {
            activeOrders[i] = activeOrders[i].copy(orderNo = orderNo)
            saveOrder(snCode)
        }
    }

    private fun enterShowerState(orderNo: String?, snCode: String, device: DeviceInfo, autoDiscon: Int = 0) {
        sessionDevice = device
        selectedDevice = device
        showDeviceDetail = false
        currentOrderNo = orderNo; isShowering = true
        activeDeviceSnCodes += snCode

        val restoredRemaining = PrefsHelper.getAutoDisconRemain(snCode)
        autoDisConSec = restoredRemaining.takeIf { it > 0 } ?: autoDiscon
        val deadline = if (autoDisConSec > 0) {
            PrefsHelper.deviceDeadline(snCode, autoDisConSec)
        } else 0L

        val now = System.currentTimeMillis()
        val st = PrefsHelper.getStartedAt(snCode)
        val isValidSt = st > 0L && st <= now && (now - st) < 4 * 3600 * 1000L
        if (!isValidSt) {
            PrefsHelper.setStartedAt(snCode, now)
            showerElapsedSec = 0
        } else {
            showerElapsedSec = ((now - st) / 1000).toInt()
        }

        lastDeviceName = device.displayName; lastDeviceMac = device.macAddress; lastDeviceSnCode = snCode; lastDeviceEmoji = device.typeEmoji
        val waterType = if (snCode.contains(",G,") || device.displayName.contains("冷")) "冷水"
                        else if (snCode.contains(",M,") || device.displayName.contains("热")) "热水"
                        else "直饮水"
        val recentDev = cn.mudlife.app.model.RecentDevice(
            name = device.displayName,
            mac = device.macAddress,
            snCode = snCode,
            emoji = device.typeEmoji,
            waterType = waterType,
            projectId = device.projectId?.toString()
        )
        PrefsHelper.addRecentDevice(recentDev)
        recentDevices = PrefsHelper.getRecentDevices()

        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            val elapsedStart = SystemClock.elapsedRealtime() - showerElapsedSec * 1000L
            while (isShowering) {
                showerElapsedSec = ((SystemClock.elapsedRealtime() - elapsedStart) / 1000L).toInt()
                autoDisConSec = if (deadline > 0) {
                    ((deadline - System.currentTimeMillis() + 999L) / 1000L).coerceAtLeast(0L).toInt()
                } else 0
                delay(1000)
            }
        }
        monitorDevice(snCode, device)
    }

    private fun monitorDevice(snCode: String, device: DeviceInfo, immediate: Boolean = false) {
        probeJob?.cancel()
        val session = deviceSessionGeneration
        val account = accountGeneration
        val projectId = activeOrders.find { it.snCode == snCode }?.projectId
            ?: device.projectId?.toString()?.takeIf { it != "0" }
        probeJob = viewModelScope.launch {
            monitorDeviceOrder(
                drinkingWater = device.isDrinkingWater,
                foreground = deviceForeground,
                immediate = immediate,
                expectedOrderNo = { currentOrderNo },
                current = {
                    session == deviceSessionGeneration && account == accountGeneration &&
                        isShowering && showerSnCode == snCode && !isStopping && !showAutoCloseDialog
                },
                query = {
                    deviceService.queryUsingSafe(
                        snCode = snCode, auth = NetworkModule.authFields(overrideProjectId = projectId)
                    )
                },
                onOrder = { orderNo ->
                    if (currentOrderNo != orderNo) {
                        currentOrderNo = orderNo
                        updateOrderNo(snCode, orderNo)
                    }
                },
                onEnded = { onAutoClose(snCode) }
            )
        }
    }

    /**
     * 设备自动关闭：停止计时，查询消费金额，弹出确认框。
     * 用户点确认后才真正退出（finishShower）。
     */
    private fun onAutoClose(snCode: String) {
        if (!isShowering || isStopping || showAutoCloseDialog || showerSnCode != snCode) return
        // 停止计时（弹窗期间洗澡界面不再走秒）
        timerJob?.cancel(); probeJob?.cancel()

        autoCloseDeviceName = sessionDevice?.displayName ?: lastDeviceName.ifEmpty { "热水器" }
        autoCloseElapsed = showerElapsedSec
        autoCloseConsumed = null
        autoCloseLoading = true
        showAutoCloseDialog = true

        val startTime = PrefsHelper.getStartedAt(snCode)
        val order = activeOrders.find { it.snCode == snCode }
        if (sessionDevice?.isDrinkingWater == true) DeviceCommands.recordWaterStop(PrefsHelper.waterWidgetOwner, snCode)
        val closingOrderNo = currentOrderNo.orEmpty()
        val project = order?.projectId ?: sessionDevice?.projectId?.toString()?.takeIf { it != "0" }
        val generation = deviceSessionGeneration
        // The device is already stopped. Dismissing the receipt must not own cleanup.
        clearActiveRecord(snCode, onlyIfCurrent = true)

        settlementJob = viewModelScope.launch {
            val amount = queryDeviceSettlement(closingOrderNo, project, startTime) { month ->
                if (generation == deviceSessionGeneration) deviceBills.markDirty(month)
            }
            if (generation == deviceSessionGeneration) {
                autoCloseConsumed = amount
                autoCloseLoading = false
            }
        }
    }

    /** 用户点确认：退出洗澡界面并清理 */
    fun confirmAutoClose() {
        showAutoCloseDialog = false
        val snCode = showerSnCode ?: ""
        finishShower(snCode, alreadyClosed = true)
        reloadDeviceOrders()
    }

    // ════════════════════════════════════════════
    fun stopShower() {
        if (!isShowering || isStopping) return
        val snCode = showerSnCode ?: ""
        val oNo = currentOrderNo.orEmpty()

        if (!DeviceCommands.acquire(snCode)) { toastMessage = "该设备正在处理，请稍候"; return }
        isStopping = true
        probeJob?.cancel()
        val session = deviceSessionGeneration
        stopDeviceJob = viewModelScope.launch {
            try {
                val activeOrder = activeOrders.find { it.snCode == snCode }
                val devPid = activeOrder?.projectId ?: sessionDevice
                    ?.projectId?.toString()?.takeIf { it != "0" }
                val devAuth = NetworkModule.authFields(overrideProjectId = devPid)

                var orderNo = oNo
                if (orderNo.isBlank()) {
                    val p = deviceService.queryUsingSafe(snCode = snCode, auth = devAuth)
                    if (verifyOrder(p) == OrderVerification.UNKNOWN) {
                        toastMessage = "暂时无法确认订单，请稍后重试"
                        return@launch
                    }
                    if (verifyOrder(p) == OrderVerification.ENDED) {
                        toastMessage = "正在核对设备是否已停止"
                        return@launch
                    }
                    orderNo = p.data?.orderNo.orEmpty()
                    if (orderNo.isBlank()) {
                        toastMessage = "暂时无法确认订单，请稍后重试"
                        return@launch
                    }
                }

                // 1. 发送关阀指令
                val close = deviceService.closeOrderSafe(snCode = snCode, orderNo = orderNo, auth = devAuth)
                if (!close.success) {
                    // A request already in progress still requires confirmation.
                    if (close.errorCode != 307 && close.displayMessage?.contains("已在") != true) {
                        toastMessage = close.displayMessage ?: "关闭失败，请重试"
                        return@launch
                    }
                }

                val closedOk = DeviceCommands.confirmClose(deviceService, snCode, orderNo, devAuth)

                // 3. 关阀确认成功后：先立即退出（不阻塞），后台异步等账单结算后弹金额
                if (closedOk) {
                    val startTime = PrefsHelper.getStartedAt(snCode)  // 开阀时间戳，未开始时为 0
                    if (sessionDevice?.isDrinkingWater == true) DeviceCommands.recordWaterStop(PrefsHelper.waterWidgetOwner, snCode)
                    finishShower(snCode)
                    settlementJob = viewModelScope.launch {
                        val amount = queryDeviceSettlement(orderNo, devPid, startTime) { month ->
                            if (session == deviceSessionGeneration) deviceBills.markDirty(month)
                        }
                        if (session == deviceSessionGeneration) {
                            toastMessage = amount?.let { "已停止，本次消费 ¥%.2f".format(it) }
                                ?: "设备已停止，本次费用待结算"
                        }
                    }
                } else {
                    showerError = "关水未确认，请检查水机或重试"
                    toastMessage = "关水未确认成功，请再次点击或检查水机"
                    isStopping = false
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                toastMessage = "停止用水失败，请检查网络后重试"
            } finally {
                if (session == deviceSessionGeneration && isShowering && !showAutoCloseDialog && showerSnCode == snCode) {
                    isStopping = false
                    sessionDevice?.let { monitorDevice(snCode, it) }
                }
            }
        }.also { it.invokeOnCompletion { DeviceCommands.release(snCode) } }
    }

    /** 完成停止流程：退出洗澡界面，清理状态，显示结算结果 */
    private fun finishShower(snCode: String, alreadyClosed: Boolean = false) {
        isShowering = false
        isStopping = false

        if (!alreadyClosed) {
            clearActiveRecord(snCode, onlyIfCurrent = true)
            toastMessage = "设备已确认停止，正在核对结算"
        }

        currentOrderNo = null
        showerElapsedSec = 0
        autoDisConSec = 0
        showerSnCode = null; sessionDevice = null; timerJob?.cancel(); probeJob?.cancel()
    }

    fun logout() {
        deviceBills.clear()
        lastWalletOwner = null
        accountVerification = AccountVerification.IDLE
        accountGeneration++
        deviceSessionGeneration++
        startDeviceJob?.cancel()
        stopDeviceJob?.cancel()
        settlementJob?.cancel()
        isStartingShower = false
        startSubmitted = false
        isSwitchingWater = false
        isStopping = false
        showAutoCloseDialog = false
        lifeRequests.invalidate()
        refreshGeneration++; refreshJob?.cancel(); isRefreshing = false
        probeJob?.cancel()
        candidateUseCode = ""; showDryerCodeModal = false; isRollingUseCode = false; savingUseCode = false; remainUseCodeTimes = 20
        orderVerificationJob?.cancel()
        isVerifyingOrders = false
        managersInitialized = false
        unverifiedOrders.clear()
        // 停止所有后台任务
        timerJob?.cancel()


        NetworkModule.clearAuth()

        // 重置所有状态
        isShowering = false
        showerSnCode = null
        currentOrderNo = null
        showerElapsedSec = 0
        showerError = null
        toastMessage = null
        kickedOut = false
        selectedDevice = null
        sessionDevice = null
        showDeviceDetail = false
        lastDeviceName = ""; lastDeviceMac = ""; lastDeviceSnCode = ""; lastDeviceEmoji = "🚰"
        recentDevices = emptyList()
        activeOrders.clear()
        activeDeviceSnCodes = emptySet()
        useCodeData = null
        walletInfo = null
    }

    private fun clearActiveRecord(snCode: String, onlyIfCurrent: Boolean = false) {
        val stored = PrefsHelper.getActiveOrders().firstOrNull { it.snCode == snCode }
        val local = activeOrders.find { it.snCode == snCode } ?: unverifiedOrders.find { it.snCode == snCode }
        activeOrders.removeAll { it.snCode == snCode }
        unverifiedOrders.removeAll { it.snCode == snCode }
        activeDeviceSnCodes -= snCode
        if (onlyIfCurrent && stored != null && stored != local) return
        PrefsHelper.setStartedAt(snCode, 0L)
        PrefsHelper.clearAutoDiscon(snCode)
        saveOrder(snCode)
    }

    private fun saveOrder(snCode: String): Boolean {
        val confirmed = activeOrders.find { it.snCode == snCode }
        if (confirmed != null) unverifiedOrders.removeAll { it.snCode == snCode }
        return PrefsHelper.writeDeviceOrder(snCode, confirmed ?: unverifiedOrders.find { it.snCode == snCode })
    }

    internal fun reloadDeviceOrders() {
        if (!managersInitialized) return
        val saved = PrefsHelper.getActiveOrders().associateBy { it.snCode }
        val current = showerSnCode
        if (isShowering && !isStopping && !showAutoCloseDialog && current != null) {
            val index = activeOrders.indexOfFirst { it.snCode == current }
            val local = activeOrders.getOrNull(index)
            val stored = saved[current]
            if (local != null && local.orderNo.isBlank() && stored != null && stored.orderNo.isNotBlank() &&
                local.copy(orderNo = stored.orderNo) == stored) {
                activeOrders[index] = stored
                currentOrderNo = stored.orderNo
            } else if (stored != local || local == null) {
                onAutoClose(current)
                return
            }
        }
        activeOrders.removeAll { it.snCode != current && saved[it.snCode] != it }
        unverifiedOrders.removeAll { it.snCode != current && saved[it.snCode] != it }
        val known = (activeOrders + unverifiedOrders).map { it.snCode }.toSet()
        unverifiedOrders.addAll(saved.values.filter { it.snCode !in known })
        activeDeviceSnCodes = activeDeviceSnCodes.intersect(saved.keys)
        if (unverifiedOrders.isNotEmpty()) cleanInactiveOrders()
    }

    fun isDeviceActive(snCode: String) = snCode in activeDeviceSnCodes



    init {
        viewModelScope.launch {
            DeviceSession.expirations.collect { revision ->
                if (revision != 0L && PrefsHelper.lifeSessionExpired) {
                    logout()
                    kickedOut = true
                }
            }
        }
    }

    fun lifeAccountAuthenticated() {
        kickedOut = false
        walletJob?.cancel()
        accountVerification = AccountVerification.IDLE
        deviceBills.clear()
        lifeRequests.invalidate()
        walletInfo = null; useCodeData = null
        candidateUseCode = ""; showDryerCodeModal = false; isRollingUseCode = false; savingUseCode = false
        refreshWallet(); loadUseCode()
    }

    fun refreshWalletOnHomeEntry() {
        if (lastWalletOwner == PrefsHelper.userId && SystemClock.elapsedRealtime() - lastWalletRequestAt < 60_000L) return
        refreshWallet()
    }

    fun refreshWallet(): Job {
        walletJob?.takeIf { it.isActive }?.let { return it }
        if (!PrefsHelper.isLoggedIn) return Job().apply { complete() }
        lastWalletOwner = PrefsHelper.userId
        lastWalletRequestAt = SystemClock.elapsedRealtime()
        return lifeRequests.launch {
            verifyAccount(status = { accountVerification = it }, onFailure = { error ->
                val message = error.message.orEmpty()
                if (listOf("Unable to resolve host", "No address associated", "Network is unreachable", "Failed to connect")
                        .any { message.contains(it, ignoreCase = true) }) {
                    toastMessage = "网络连接失败，请检查网络设置"
                }
            }) {
                val response = request { NetworkModule.apiService.getWalletSafe() }
                if (response.success) walletInfo = response.data
                response.success
            }
        }.also { walletJob = it }
    }

    private var useCodeJob: Job? = null
    var savingUseCode by mutableStateOf(false)
        private set

    private fun showUseCode(data: UseCodeData) {
        useCodeData = data
        PrefsHelper.useCode = data.useCode.orEmpty()
        PrefsHelper.useCodeStatus = data.useCodeStatus == 1
        if (PrefsHelper.useCodeLastConfirmedAt != 0L) PrefsHelper.useCodeLastConfirmedAt = 0L
        if (data.remainTimes in 0..20) remainUseCodeTimes = data.remainTimes
    }

    fun loadUseCode(): Job {
        useCodeJob?.takeIf { it.isActive }?.let { return it }
        return lifeRequests.launch {
            try {
                val resp = request { deviceService.getUseCodeSafe() }
                if (resp.success && resp.data != null) showUseCode(resp.data)
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
        }.also { useCodeJob = it }
    }

    private fun changeUseCode(block: suspend AccountRequests.Request.() -> Unit) {
        if (savingUseCode || isRollingUseCode) return
        useCodeJob?.cancel()
        useCodeJob = lifeRequests.launch {
            savingUseCode = true
            try {
                block()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { toastMessage = "网络请求失败，请检查网络" }
            finally { if (isCurrent) savingUseCode = false }
        }
    }

    fun toggleUseCodeStatus(enabled: Boolean) = changeUseCode {
        val newStatus = if (enabled) 1 else 0
        val resp = request { deviceService.updateUseCodeStatusSafe(newStatus, NetworkModule.authFields()) }
        if (resp.success) {
            useCodeData = useCodeData?.copy(useCodeStatus = newStatus)
                ?: UseCodeData(useCode = PrefsHelper.useCode, useCodeStatus = newStatus)
            PrefsHelper.useCodeStatus = enabled
            toastMessage = if (enabled) "吹风机使用码已开启" else "吹风机使用码已关闭"
        } else toastMessage = resp.displayMessage.orEmpty().ifEmpty { "操作失败" }
    }

    fun openDryerCodeModal() {
        if (savingUseCode) return
        if (candidateUseCode.isEmpty() && remainUseCodeTimes <= 0) {
            toastMessage = "今日抽选机会已用尽"
            return
        }
        showDryerCodeModal = true
        if (candidateUseCode.isEmpty()) rollNewUseCode()
    }

    fun closeDryerCodeModal() {
        showDryerCodeModal = false
        candidateUseCode = ""
    }

    fun rollNewUseCode() {
        if (isRollingUseCode || savingUseCode) return
        if (remainUseCodeTimes <= 0) {
            toastMessage = "今日抽选机会已用尽"
            return
        }
        lifeRequests.launch {
            isRollingUseCode = true
            try {
                val resp = request { deviceService.generateUseCodeSafe(NetworkModule.authFields()) }
                if (resp.success && resp.data != null) {
                    if (resp.data.useCode.isNotEmpty()) {
                        candidateUseCode = resp.data.useCode
                    }
                    if (resp.data.remainTimes in 0..20) {
                        remainUseCodeTimes = resp.data.remainTimes
                    } else if (remainUseCodeTimes > 0) {
                        remainUseCodeTimes--
                    }
                } else {
                    toastMessage = resp.displayMessage.orEmpty().ifEmpty { "抽选新码失败" }
                }
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {
                toastMessage = "网络请求失败，请检查网络"
            } finally {
                if (isCurrent) isRollingUseCode = false
            }
        }
    }

    fun confirmUseCandidateCode() {
        val codeToUse = candidateUseCode.trim().ifEmpty { return }
        changeUseCode {
            val auth = NetworkModule.authFields()
            val saved = request { deviceService.setUseCodeSafe(codeToUse, auth) }
            if (!saved.success) {
                toastMessage = saved.displayMessage.orEmpty().ifEmpty { "设置新码失败" }
                return@changeUseCode
            }

            // The previous code is obsolete even if enabling the new one fails.
            useCodeData = null
            PrefsHelper.useCode = ""
            PrefsHelper.useCodeStatus = false
            val enabled = request { deviceService.updateUseCodeStatusSafe(1, auth) }
            var latest: UseCodeData? = null
            for (attempt in 0 until 3) {
                val response = request { deviceService.getUseCodeSafe() }
                if (response.success && response.data?.useCode == codeToUse) {
                    latest = response.data
                    if (latest.useCodeStatus == 1 || !enabled.success) break
                }
                if (attempt < 2) delay(400L * (attempt + 1))
            }
            if (latest == null) {
                toastMessage = "服务器尚未同步新码，请稍后重试"
                return@changeUseCode
            }
            showUseCode(latest)
            showDryerCodeModal = false
            candidateUseCode = ""
            toastMessage = if (latest.useCodeStatus == 1) "已成功更换并激活吹风机码" else "新码已设置，当前未开启"
        }
    }

    fun pullRefresh() {
        if (refreshJob?.isActive == true) return
        val generation = ++refreshGeneration
        isRefreshing = true
        refreshJob = viewModelScope.launch {
            try {
                val work = mutableListOf(syncProjectAccounts(), refreshWallet(), loadUseCode(), logistics.loadQzhqUseCode())
                cleanInactiveOrders()
                orderVerificationJob?.let(work::add)
                work.joinAll()
            } finally { if (generation == refreshGeneration) isRefreshing = false }
        }
    }

    private fun syncProjectAccounts(): Job = lifeRequests.launch {
        try {
            val owner = PrefsHelper.loginCode
            val response = request { deviceService.getUserProjectsSafe() }
            if (response.success && !response.data.isNullOrEmpty()) {
                val accounts = response.data.associate { it.projectId.toString() to it.accountId.toString() }
                NetworkModule.saveProjectAccounts(owner, accounts)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { /* Keep the existing account mapping on a transient error. */ }
    }
}
