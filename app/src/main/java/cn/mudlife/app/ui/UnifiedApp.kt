package cn.mudlife.app.ui

import android.app.Activity
import android.content.Intent
import android.view.WindowManager
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import cn.mudlife.app.BuildConfig
import cn.mudlife.app.ui.theme.*
import cn.mudlife.app.utils.AccountGuideRun
import cn.mudlife.app.utils.PrefsHelper
import cn.mudlife.app.utils.HapticHelper
import cn.mudlife.app.utils.UpdateManager
import cn.mudlife.app.widget.DrinkingWaterWidget
import cn.mudlife.app.widget.WaterWidgetControlService
import cn.mudlife.campuscard.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

@Composable
fun UnifiedApp(life: MainViewModel, campus: CampusViewModel, timetableRequest: Int) {
    val activity = LocalContext.current as ComponentActivity
    val timetableFeature = activity.application as TimetableFeature
    val timetableOwner = remember(campus.hasSession, campus.selected, campus.currentCard?.number, campus.updatedAt) {
        campus.session.timetableOwner
    }
    val timetablePage = timetableFeature.rememberTab(activity, timetableOwner)
    val tap = { HapticHelper.tick(activity) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var foreground by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var loggedIn by rememberSaveable { mutableStateOf(PrefsHelper.isLoggedIn) }
    var phone by rememberSaveable { mutableStateOf(PrefsHelper.telephone) }
    val lifeExpired = life.kickedOut || PrefsHelper.lifeSessionExpired
    LaunchedEffect(lifeExpired) {
        if (lifeExpired) {
            loggedIn = false
            phone = ""
        }
    }
    // Each widget tap selects the route before the first frame, including onNewIntent.
    var tab by rememberSaveable(timetableRequest) { mutableIntStateOf(if (timetableRequest > 0) 1 else 0) }
    val guide = remember { PrefsHelper.accountGuide }
    val hasAccount = loggedIn || life.logistics.isQzhqLoggedIn || campus.hasSession
    var guideEnabled by remember { mutableStateOf(guide.enabled) }
    val replayGuide = BuildConfig.DEBUG && activity.intent.getBooleanExtra("preview_account_guide", false)
    val installedUpdate = remember(activity) {
        @Suppress("DEPRECATION")
        val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
        info.lastUpdateTime > info.firstInstallTime
    }
    var guideRun by rememberSaveable { mutableStateOf<AccountGuideRun?>(null) }
    var guideChecked by rememberSaveable { mutableStateOf(false) }
    var showGuideLocation by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable(timetableRequest) { mutableStateOf(when {
        timetableRequest > 0 -> ""
        replayGuide || guide.shouldShow(hasAccount, BuildConfig.VERSION_CODE, installedUpdate) -> "setup"
        campus.startupCode -> "card"
        else -> ""
    }) }

    LaunchedEffect(Unit) {
        life.updates.checkUpdateOnStartup()
        if (replayGuide) activity.intent.removeExtra("preview_account_guide")
        if (timetableRequest == 0 && (!guideChecked || replayGuide)) {
            guideChecked = true
            val started = guide.start(hasAccount, BuildConfig.VERSION_CODE, installedUpdate)
            guideRun = if (replayGuide) AccountGuideRun.MANUAL else started
            guideEnabled = guide.enabled
            if (guideRun != null) page = "setup"
            else if (page == "setup") page = ""
        }
    }
    LaunchedEffect(campus.returnHomeAfterRecharge) {
        if (campus.returnHomeAfterRecharge) {
            tab = 0
            page = ""
            campus.rechargeShown()
        }
    }
    var campusLogin by rememberSaveable { mutableStateOf(false) }
    var featureBack by rememberSaveable { mutableIntStateOf(2) }
    var rechargeBack by rememberSaveable { mutableStateOf("") }
    val loginLife = { campusLogin = true }
    val pageState = rememberSaveableStateHolder()
    var pending by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf("") }
    var account by remember { mutableStateOf("") }
    var showSchoolTestTools by rememberSaveable { mutableStateOf(false) }
    var logisticsLogin by rememberSaveable { mutableStateOf(false) }
    var appearancePicker by remember { mutableStateOf<PreferencePicker?>(null) }
    val theme = LocalThemeReveal.current
    var codesBack by rememberSaveable { mutableStateOf("") }
    val snackbar = remember { SnackbarHostState() }
    val school = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) {
            val confirmed = it.data?.getBooleanExtra("payment_confirmed", false) == true
            campus.authenticated(paymentConfirmed = confirmed)
            if (confirmed)
                campus.confirmedPayment(it.data?.getStringExtra("payment_kind").orEmpty())
        } else if (campus.hasSession) campus.refresh()
    }
    val loginSchool = {
        if (campus.session.storageAvailable) {
            school.launch(Intent(activity, SchoolActivity::class.java))
        } else {
            android.widget.Toast.makeText(activity, SCHOOL_STORAGE_UNAVAILABLE, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    val resetSchool = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) {
            campus.authenticated()
            loginSchool()
        } else if (campus.hasSession != campus.session.hasSession) {
            campus.authenticated()
        }
    }
    val openRecharge = { featureBack = tab; rechargeBack = page; if (campus.session.pendingCheckout.isNotBlank()) pending = true else page = "recharge" }
    val openPayment: () -> Unit = {
        page = "card"
        if (!campus.hasSession || campus.needsLogin) loginSchool()
    }
    val openElectric = { featureBack = tab; page = "electric" }
    val openCodes = { codesBack = ""; page = "codes" }
    DisposableEffect(lifecycle, campus, life) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    foreground = true
                    campus.resume()
                    life.setDeviceForeground(true)
                    life.logistics.validateQzhqSession()
                }
                Lifecycle.Event.ON_PAUSE -> { foreground = false; campus.pause(); life.setDeviceForeground(false) }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (foreground) {
            campus.resume()
            life.logistics.validateQzhqSession()
        }
        onDispose { lifecycle.removeObserver(observer); campus.pause() }
    }
    LaunchedEffect(loggedIn, phone) {
        if (loggedIn) {
            life.initManagers()
            life.deviceBills.attach(activity)
            life.deviceBills.preload()
        }
        DrinkingWaterWidget.refresh(activity)
    }
    LaunchedEffect(life.isStartingShower, life.startSubmitted, life.isStopping, life.activeOrders.toList(), life.unverifiedOrders.toList()) {
        DrinkingWaterWidget.refresh(activity)
    }
    val waterOrderRevision by WaterWidgetControlService.orderRevision.collectAsState()
    LaunchedEffect(waterOrderRevision, foreground) {
        if (loggedIn && foreground) life.reloadDeviceOrders()
    }
    LaunchedEffect(campus.paymentNotice, campus.billRefreshRevision) {
        campus.paymentNotice?.let {
            snackbar.showSnackbar(it)
            campus.dismissPaymentNotice()
        }
    }
    // A restored task may still carry the old balance-detail route.
    val onCardPage = page == "card" || page == "balance"
    val codeVisible = onCardPage && campus.hasSession && !campus.needsLogin
    LaunchedEffect(codeVisible, campus.currentCard?.account, campus.needsLogin) { campus.codeVisibility(codeVisible) }
    LaunchedEffect(tab, page, campus.currentCard?.account, campus.hasSession) {
        if (campus.hasSession) when {
            page == "electric" -> campus.loadElectric()
            onCardPage || tab == 0 && page.isEmpty() -> campus.refreshVisibleBalance()
        }
    }
    LaunchedEffect(page) {
        if (page == "accounts") {
            if (!campus.needsLogin) campus.refresh()
            if (!lifeExpired && loggedIn) life.refreshWallet()
            life.logistics.validateQzhqSession(force = true)
        } else if (page == "setup") life.logistics.validateQzhqSession()
    }
    LaunchedEffect(page, campus.currentCard?.account, campus.config?.feeItem) {
        if (page == "recharge" && campus.currentCard != null) campus.loadRechargeRules()
    }
    DisposableEffect(codeVisible, foreground, campus.brightCode) {
        val enabled = codeVisible && foreground && campus.brightCode
        val previous = activity.window.attributes.screenBrightness
        if (enabled) {
            activity.window.attributes = activity.window.attributes.apply { screenBrightness = 1f }
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose { if (enabled) {
            activity.window.attributes = activity.window.attributes.apply { screenBrightness = previous }
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } }
    }
    val scope = rememberCoroutineScope()
    val entryTransition = remember { Animatable(1f) }
    var leavingGuide by remember { mutableStateOf(false) }
    val enterHome: (Boolean) -> Unit = { remind ->
        leavingGuide = true
        scope.launch {
            entryTransition.animateTo(0f, tween(100))
            tab = 0
            page = ""
            entryTransition.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
            leavingGuide = false
            if (remind) showGuideLocation = true
        }
    }
    val selectAccount: (String) -> Unit = {
        when {
            it == "school" && (!campus.hasSession || campus.needsLogin) -> loginSchool()
            it == "life" && !loggedIn -> loginLife()
            it == "logistics" && !life.logistics.isQzhqLoggedIn -> logisticsLogin = true
            else -> account = it
        }
    }
    val signedInAccounts = listOf(campus.hasSession && !campus.needsLogin, loggedIn, life.logistics.isQzhqLoggedIn).count { it }
    val setGuideEnabled: (Boolean) -> Unit = { enabled ->
        guide.setEnabled(enabled)
        guideEnabled = enabled
    }
    val back = {
        when (page) {
            "setup" -> if (!leavingGuide) activity.finish() else Unit
            "codes", "bath", "dryer" -> page = codesBack
            "recharge" -> { page = rechargeBack; tab = featureBack }
            "electric" -> { page = ""; tab = featureBack }
            "" -> tab = 0
            else -> page = ""
        }
    }
    BackHandler(page.isNotEmpty() || tab != 0, onBack = back)
    val edgeRoot = page.isEmpty()
    val showNavigation = edgeRoot && (tab != 0 || !life.isShowering)
    Scaffold(
        containerColor = AppColors.Background,
        snackbarHost = {
            SnackbarHost(snackbar) { data ->
                if (data.visuals.message == PaymentPolicy.message(PaymentState.PAID) ||
                    data.visuals.message == PaymentPolicy.message(PaymentState.CREDITED)) {
                    PaymentConfirmationNotice(data.visuals.message)
                } else {
                    Snackbar(data)
                }
            }
        },
        bottomBar = {
            if (showNavigation) {
                CampusNavigationBar(tab, life.updates.updateInfo != null) { tab = it }
            }
        }
    ) { insets ->
        val guideMotion = if (leavingGuide) Modifier.graphicsLayer {
            if (page == "setup") alpha = entryTransition.value
            else if (page.isEmpty() && tab == 0) translationY = 8.dp.toPx() * (1f - entryTransition.value)
        } else Modifier
        Box(Modifier.fillMaxSize().then(guideMotion)) {
            val frame = if (edgeRoot || page == "setup") Modifier else Modifier.padding(insets).consumeWindowInsets(insets)
            RouteMotion(tab, page, frame) {
            pageState.SaveableStateProvider(page.ifEmpty { "tab:$tab" }) {
            when {
                page == "setup" -> {
                    guideRun?.let { run -> AccountGuide(
                        school = campus.hasSession, campus = loggedIn, logistics = life.logistics.isQzhqLoggedIn,
                        schoolExpired = campus.needsLogin, logisticsExpired = life.logistics.qzhqSessionExpired,
                        presentation = run, contentInsets = insets,
                        leaving = leavingGuide, onSelect = selectAccount,
                        onContinue = { completed ->
                            if (!leavingGuide) {
                                val remind = guide.finish(run, completed)
                                guideEnabled = guide.enabled
                                enterHome(remind)
                            }
                        }
                    ) }
                }
                page in setOf("codes", "bath", "dryer") -> Column {
                    PageTitle(when (page) { "bath" -> "洗浴使用码"; "dryer" -> "吹风机使用码"; else -> "使用码" }, back = { page = codesBack })
                    UseCodesPage(viewModel = life, codeKind = if (page == "codes") "all" else page, onLifeLogin = loginLife)
                }
                page == "accounts" -> AccountPage(campus, life, loggedIn, lifeExpired, back = back, openTestTools = { showSchoolTestTools = true }, select = selectAccount)
                page == "electric" || page == "recharge" -> Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                    PageTitle(if (page == "electric") "电费" else "校园卡充值", back = back, padded = false)
                    if (!campus.hasSession || campus.needsLogin) SchoolLogin(loginSchool)
                    else if (page == "electric") ElectricPage(campus, showPending = { pending = true }) { dorm, quantity, fen ->
                        if (campus.session.pendingCheckout.isNotBlank()) pending = true
                        else school.launch(Intent(activity, SchoolActivity::class.java).putExtra("mode", "electric")
                            .putExtra("dorm", dorm.toJson().toString()).putExtra("quantity", quantity).putExtra("fen", fen)
                            .putExtra("notice", campus.electricRules?.notice.orEmpty()))
                    } else RechargePage(campus) { fen, target ->
                        val card = campus.currentCard
                        if (campus.session.pendingCheckout.isNotBlank()) pending = true
                        else if (card != null && !card.blocked) {
                            page = rechargeBack; tab = featureBack
                            school.launch(Intent(activity, SchoolActivity::class.java).putExtra("mode", "payment")
                                .putExtra("account", card.account).putExtra("target", target).putExtra("fen", fen))
                        }
                    }
                }
                onCardPage -> Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                    PageTitle("校园付款码", back = back, padded = false)
                    if (!campus.hasSession || campus.needsLogin) SchoolLogin(loginSchool)
                    else UnifiedCardPage(campus, openRecharge)
                }
                tab == 0 -> {
                    val services: @Composable (() -> Unit) -> Unit = { scan ->
                        HomeCampusServices(campus, onPayment = openPayment, onRecharge = openRecharge, onScan = scan,
                            onElectric = openElectric, onCodes = openCodes)
                    }
                    if (loggedIn) MainScreen(phone, life, onUseCodes = openCodes,
                        campusServices = services, onCampusRefresh = { campus.refreshBalance() }, pageInsets = insets)
                    else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(insets).padding(horizontal = 22.dp)) {
                        HomePageHeader()
                        services(loginLife)
                        SettingsRow("账号管理", Icons.Outlined.ManageAccounts) { page = "accounts" }
                    }
                }
                tab == 1 -> {
                    if (timetablePage != null) timetablePage.Content(insets) { tab = 0 }
                    else Column(Modifier.fillMaxSize().padding(insets).padding(horizontal = 22.dp)) {
                        PageTitle("我的课表", padded = false)
                        when {
                            !campus.hasSession || campus.needsLogin -> {
                                Text("第 1 步 / 共 4 步 · 登录学校账号并确认校园卡归属。教务会复用可用的登录，必要时会再要求认证。", color = AppColors.TextSecondary)
                                TextButton(onClick = loginSchool) { Text("登录学校账号") }
                            }
                            campus.busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                            else -> {
                                Text(campus.error ?: "暂未取得学校账号对应的学号。", color = AppColors.TextSecondary)
                                TextButton(onClick = campus::refresh) { Text("重新读取") }
                            }
                        }
                    }
                }
                tab == 2 -> UnifiedBillsPage(campus, life, loggedIn, loginSchool, openRecharge,
                    pageInsets = if (edgeRoot) insets else PaddingValues(0.dp))
                else -> UnifiedProfile(accounts = { page = "accounts" },
                    signedInAccounts = signedInAccounts,
                    guideEnabled = guideEnabled, onGuideEnabled = setGuideEnabled,
                    checkingUpdate = life.updates.isCheckingUpdate, updateVersion = life.updates.updateInfo?.versionName,
                    checkUpdate = { life.updates.checkUpdate(true) },
                    openPicker = { if (!theme.transitioning) appearancePicker = it },
                    pageInsets = if (edgeRoot) insets else PaddingValues(0.dp))
            }
            }
            }
            if (edgeRoot) Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars)
                .background(Brush.verticalGradient(listOf(AppColors.Background.copy(alpha = .45f), Color.Transparent))))
        }
    }
    appearancePicker?.let { picker ->
        val dismiss = { appearancePicker = null }
        val (mode, palette) = LocalAppearance.current
        PreferenceDialog(picker.title, dismiss) {
            when (picker) {
                PreferencePicker.MODE -> AppearanceOptions(mode, dismiss) { next, point ->
                    dismiss()
                    theme.select(next, point)
                }
                PreferencePicker.PALETTE -> PaletteOptions(palette, dismiss) { next, point ->
                    dismiss()
                    theme.selectPalette(next, point)
                }
            }
        }
    }
    AppUpdateDialog(life.updates)
    if (showGuideLocation) AlertDialog(
        onDismissRequest = { showGuideLocation = false },
        title = { Text("启动引导已关闭") },
        text = { Text("以后可在「我的 → 偏好设置 → 启动引导」重新开启。") },
        confirmButton = { TextButton(onClick = { showGuideLocation = false }) { Text("知道了") } }
    )
    MudLifeToast(life.toastMessage, bottomSpacing = if (showNavigation) 82.dp else 16.dp) { life.toastMessage = null }
    if (account.isNotEmpty()) {
        val selected = account
        val connected = when (selected) { "school" -> campus.hasSession; "life" -> loggedIn; else -> life.logistics.isQzhqLoggedIn }
        val title = when (selected) { "school" -> "学校账号"; "life" -> "趣智校园"; else -> "趣智后勤热水" }
        AlertDialog(onDismissRequest = { account = "" }, title = { Text(title) }, text = {
            Column {
                Text(if (selected == "life" && lifeExpired || selected == "logistics" && life.logistics.qzhqSessionExpired ||
                    selected == "school" && campus.needsLogin) "登录已失效"
                    else if (connected) "已登录" else "未登录", color = AppColors.TextSecondary)
                if (selected != "school" && connected) TextButton(onClick = { tap()
                    codesBack = page; page = "codes"; account = ""
                }) { Text("使用码") }
                TextButton(onClick = { tap()
                    account = ""
                    when (selected) { "school" -> loginSchool(); "life" -> loginLife(); else -> logisticsLogin = true }
                }) { Text(if (connected || (selected == "life" && lifeExpired) || (selected == "logistics" && life.logistics.qzhqSessionExpired)) "重新登录" else "登录") }
                if (connected) TextButton(onClick = { tap(); account = ""; logout = selected }) { Text("退出登录", color = AppColors.Danger) }
            }
        }, confirmButton = { TextButton(onClick = { tap(); account = "" }) { Text("关闭") } })
    }
    if (BuildConfig.DEBUG && showSchoolTestTools) AlertDialog(
        onDismissRequest = { showSchoolTestTools = false },
        title = { Text("测试工具") },
        text = { Text("从头测试学校登录时使用。将清除本应用内的校园卡、统一认证和教务登录，再打开校方登录页。已导入的课表、手动修改和其他账号会保留。") },
        confirmButton = { TextButton(onClick = {
            tap()
            showSchoolTestTools = false
            resetSchool.launch(Intent().setClassName(activity, "cn.mudlife.app.timetable.SchoolAuthResetActivity"))
        }) { Text("重置并重新登录", color = AppColors.Danger) } },
        dismissButton = { TextButton(onClick = { showSchoolTestTools = false }) { Text("关闭") } }
    )
    if (campusLogin) CampusServiceLoginDialog(onDismiss = { campusLogin = false }, onLoginSuccess = {
        life.lifeAccountAuthenticated()
        phone = it
        loggedIn = true
    })
    if (logisticsLogin) ServiceLoginDialog(
        accountName = "趣智后勤热水",
        initialPhone = PrefsHelper.qzhqPhone.ifEmpty { PrefsHelper.telephone },
        onDismiss = { logisticsLogin = false },
        onPasswordSubmit = life.logistics::loginQzhq,
        onSmsSubmit = life.logistics::smsLoginQzhq,
        onSendSms = life.logistics::sendQzhqSmsCode
    )
    if (pending) {
        val session = campus.session
        val entry = campus.pendingElectricEntry
        val electric = session.pendingKind == "electric"
        val owned = session.ownsPendingPayment
        val payment = PendingPayment.capture(session)
        val canContinue = payment != null && (!electric || session.canResumeElectric)
        val checking = campus.paymentChecking
        var confirmClear by remember { mutableStateOf(false) }
        if (session.pendingCheckout.isBlank()) {
            LaunchedEffect(Unit) { pending = false }
        } else AlertDialog(
            onDismissRequest = { pending = false },
            title = { Text(if (confirmClear) "确认已处理这笔电费？" else if (electric) "电费订单" else "有待核对的充值") },
            text = {
                Column {
                    when {
                        confirmClear -> Text("请先确认已补电或退款。清除本机记录不会撤销学校订单，也不会发起退款。")
                        !owned -> Text("请切回原校园卡。旧版未记录所属卡的订单，请在学校流水核对后清除。")
                        electric -> {
                            Text(entry?.message ?: "请先核对原订单，避免重复充值。")
                            Text("金额 ¥ " + Money.yuan(session.pendingFen), modifier = Modifier.padding(top = 12.dp))
                            if (session.pendingOrderId.isNotBlank()) Text("订单号 " + session.pendingOrderId)
                        }
                        canContinue -> Text("继续原订单，避免重复充值。")
                        else -> Text("请在一卡通核对这笔充值。")
                    }
                    if (!confirmClear) {
                        if (canContinue) TextButton(enabled = !checking, onClick = {
                            tap(); pending = false
                            school.launch(Intent(activity, SchoolActivity::class.java)
                                .putExtra("mode", if (electric) "electric" else "payment"))
                        }) { Text("继续原订单") }
                        TextButton(enabled = !checking && session.canDismissPending, onClick = {
                            tap()
                            if (entry != null) confirmClear = true
                            else { campus.dismissPendingOrder(); pending = false }
                        }) { Text("我已核对，清除本机记录") }
                    }
                }
            },
            confirmButton = {
                if (confirmClear) TextButton(enabled = !checking && owned, onClick = {
                    tap(); campus.dismissPendingOrder(); pending = false
                }) { Text("已处理，清除记录") }
                else TextButton(enabled = !checking && payment != null, onClick = {
                    tap(); campus.checkPendingPayment(manual = true); pending = false
                }) { Text(if (checking) "正在核对…" else if (electric) "核对支付与入账" else "查询支付结果") }
            },
            dismissButton = { TextButton(onClick = { tap(); pending = false }) { Text("返回") } }
        )
    }
    if (logout.isNotEmpty()) AlertDialog(onDismissRequest = { logout = "" }, title = { Text("退出${when (logout) { "school" -> "学校"; "logistics" -> "后勤"; else -> "趣智校园" }}账号？") },
        text = { Text(if (life.isShowering && logout == "life") "退出不会停止当前出水。" else "下次使用该账号需要重新登录。") },
        confirmButton = { TextButton(onClick = { tap()
            if (logout == "school") { campus.logout(); CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush() }
            else if (logout == "logistics") life.logistics.logoutQzhq()
            else { PrefsHelper.clearLifeAccount(); life.logout(); loggedIn = false; phone = "" }
            logout = ""
        }) { Text("退出登录") } }, dismissButton = { TextButton(onClick = { tap(); logout = "" }) { Text("取消") } })
    if (life.kickedOut) AlertDialog(onDismissRequest = {}, title = { Text("趣智账号已下线") }, text = { Text("请重新登录趣智账号，校园卡仍可独立使用。") },
        confirmButton = { TextButton(onClick = { tap(); life.kickedOut = false; loginLife() }) { Text("重新登录") } },
        dismissButton = { TextButton(onClick = { tap(); life.kickedOut = false }) { Text("稍后") } })
}

@Composable internal fun PageTitle(title: String, back: (() -> Unit)? = null, padded: Boolean = true,
    trailing: (@Composable () -> Unit)? = null) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(horizontal = if (padded) 22.dp else 0.dp)
        .heightIn(min = 64.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) {
            IconButton(onClick = { HapticHelper.tick(context); back() }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回", Modifier.size(22.dp), tint = AppColors.TextPrimary)
            }
        }
        Text(title, Modifier.weight(1f), fontFamily = FontFamily.Serif, fontSize = 26.sp,
            fontWeight = FontWeight.Medium, color = AppColors.TextPrimary)
        trailing?.invoke()
    }
}

@Composable internal fun SchoolLogin(login: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text("江苏大学一卡通", fontFamily = FontFamily.Serif, fontSize = 22.sp)
        Text("首次使用，请完成学校认证。", color = AppColors.TextSecondary)
        Button(onClick = login, shape = RoundedCornerShape(12.dp)) { Text("登录学校账号") }
    }
}

@Composable internal fun SettingsRow(
    title: String, icon: ImageVector, trailing: String = "", badge: String? = null, action: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val click = if (action == null) Modifier else Modifier.clickable { action(); HapticHelper.tick(context) }
    Row(Modifier.fillMaxWidth().then(click).heightIn(min = 55.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(21.dp), tint = AppColors.TextPrimary)
        Text(title, Modifier.weight(1f).padding(start = 14.dp), fontSize = 15.sp)
        if (trailing.isNotEmpty()) Text(trailing, fontSize = 12.sp, color = AppColors.TextSecondary)
        if (badge != null) Text(badge, Modifier.background(AppColors.ActiveBg, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp), fontSize = 12.sp, color = AppColors.Accent)
        if (action != null) Icon(Icons.Outlined.ChevronRight, null, Modifier.padding(start = 7.dp).size(18.dp), tint = AppColors.TextSecondary)
    }
}

@Composable private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = AppColors.Card, shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 17.dp, vertical = 5.dp), content = content)
    }
}

@Composable private fun UnifiedProfile(
    accounts: () -> Unit, signedInAccounts: Int,
    guideEnabled: Boolean, onGuideEnabled: (Boolean) -> Unit,
    checkingUpdate: Boolean, updateVersion: String?, checkUpdate: () -> Unit,
    openPicker: (PreferencePicker) -> Unit, pageInsets: PaddingValues
) {
    val context = LocalContext.current
    var feedback by remember { mutableStateOf(PrefsHelper.touchFeedback) }
    val (mode, palette) = LocalAppearance.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pageInsets).padding(horizontal = 22.dp).padding(bottom = 22.dp)) {
        PageTitle("我的", padded = false)
        SettingsGroup {
            SettingsRow("账号管理", Icons.Outlined.ManageAccounts,
                if (signedInAccounts == 0) "未登录" else "$signedInAccounts 项已登录", action = accounts)
        }
        SectionLabel("偏好设置")
        SettingsGroup {
            SettingsRow("外观", Icons.Outlined.Brightness6, mode.label) { openPicker(PreferencePicker.MODE) }
            SettingsDivider()
            SettingsRow("主题色", Icons.Outlined.Palette, palette.label) { openPicker(PreferencePicker.PALETTE) }
            SettingsDivider()
            ProfileToggle("启动引导", Icons.Outlined.PlayCircleOutline, guideEnabled) {
                HapticHelper.tick(context)
                onGuideEnabled(it)
            }
            SettingsDivider()
            ProfileToggle("触感反馈", Icons.Outlined.Vibration, feedback) {
                feedback = it
                PrefsHelper.touchFeedback = it
                if (it) HapticHelper.tick(context)
            }
        }
        SectionLabel("关于")
        SettingsGroup {
            SettingsRow("GitHub", Icons.Outlined.Code) { UpdateManager.openBrowser(context, UpdateManager.GITHUB_REPO_URL) }
            SettingsDivider()
            SettingsRow("Gitee", Icons.Outlined.Download) { UpdateManager.openBrowser(context, UpdateManager.GITEE_REPO_URL) }
            SettingsDivider()
            SettingsRow(
                "检查更新", Icons.Outlined.SystemUpdate,
                trailing = if (checkingUpdate && updateVersion == null) "检查中…" else "",
                badge = updateVersion?.let { "新版本 " + it.withVersionPrefix() },
                action = checkUpdate
            )
            SettingsDivider()
            val version = BuildConfig.VERSION_NAME.withVersionPrefix()
            SettingsRow("当前版本", Icons.Outlined.Info, version + if (BuildConfig.DEBUG) " · 预览版" else "")
        }
    }
}

@Composable private fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(start = 35.dp), color = AppColors.Border.copy(alpha = .6f))
}

@Composable private fun ProfileToggle(
    title: String, icon: ImageVector, checked: Boolean, onChange: (Boolean) -> Unit
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 55.dp)
        .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
        .padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(21.dp), tint = AppColors.TextPrimary)
        Text(title, Modifier.weight(1f).padding(start = 14.dp, end = 8.dp), fontSize = 15.sp)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun PaymentConfirmationNotice(message: String) {
    Surface(
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp).widthIn(max = 420.dp),
        shape = RoundedCornerShape(18.dp),
        color = AppColors.Card,
        contentColor = AppColors.TextPrimary,
        border = BorderStroke(1.dp, AppColors.Border),
        shadowElevation = 4.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(shape = CircleShape, color = AppColors.Success.copy(alpha = .14f)) {
                Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(17.dp),
                        tint = AppColors.Success)
                }
            }
            Text(message, modifier = Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

private fun String.withVersionPrefix() = if (startsWith("v", ignoreCase = true)) this else "v$this"

private enum class PreferencePicker(val title: String) { MODE("外观"), PALETTE("主题色") }

@Composable private fun PreferenceDialog(title: String, dismiss: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect { window?.setWindowAnimations(android.R.style.Animation) }
            Text(title)
        },
        text = { Column(Modifier.heightIn(max = 330.dp).verticalScroll(rememberScrollState())) { content() } },
        confirmButton = { TextButton(onClick = dismiss) { Text("关闭") } }
    )
}

@Composable private fun AppearanceOptions(mode: ThemeMode, dismiss: () -> Unit, select: (ThemeMode, Offset) -> Unit) {
    ThemeMode.entries.forEach { option ->
        AppearanceOption(option.label, mode == option) { point ->
            if (mode == option) dismiss() else select(option, point)
        }
    }
}

@Composable private fun PaletteOptions(palette: ThemePalette, dismiss: () -> Unit, select: (ThemePalette, Offset) -> Unit) {
    ThemePalette.entries.forEach { option ->
        AppearanceOption(option.label, palette == option, swatch = {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                PaletteSwatch(option.light)
                PaletteSwatch(option.dark)
            }
        }) { point ->
            if (palette == option) dismiss() else select(option, point)
        }
    }
}

@Composable private fun PaletteSwatch(colors: AppColorSet) {
    Box(Modifier.size(23.dp).background(colors.Background, CircleShape)
        .border(1.dp, colors.Border, CircleShape), contentAlignment = Alignment.Center) {
        Box(Modifier.size(9.dp).background(colors.Accent, CircleShape))
    }
}

@Composable private fun AppearanceOption(
    label: String, selected: Boolean, swatch: @Composable () -> Unit = {}, select: (Offset) -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val interactions = remember { MutableInteractionSource() }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var press by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(interactions) {
        interactions.interactions.collect { if (it is PressInteraction.Press) press = it.pressPosition }
    }
    Row(Modifier.fillMaxWidth().onGloballyPositioned { coordinates = it }
        .selectable(selected = selected, interactionSource = interactions, indication = LocalIndication.current,
            role = Role.RadioButton, onClick = {
                val layout = coordinates
                val screen = IntArray(2).also(view::getLocationOnScreen)
                val window = IntArray(2).also(view::getLocationInWindow)
                val point = layout?.localToWindow(press ?: Offset(layout.size.width / 2f, layout.size.height / 2f))
                val origin = point?.plus(Offset((screen[0] - window[0]).toFloat(), (screen[1] - window[1]).toFloat()))
                    ?: Offset.Unspecified
                HapticHelper.tick(context)
                select(origin)
            }).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null)
        Text(label, Modifier.weight(1f).padding(start = 14.dp, end = 10.dp))
        swatch()
    }
}

@Composable private fun SectionLabel(text: String) { Text(text, fontSize = 12.sp, color = AppColors.TextSecondary, modifier = Modifier.padding(start = 14.dp, top = 20.dp, bottom = 8.dp)) }

@Composable private fun AccountPage(campus: CampusViewModel, life: MainViewModel, loggedIn: Boolean, lifeExpired: Boolean,
    back: () -> Unit, openTestTools: () -> Unit, select: (String) -> Unit) {
    val logistics = life.logistics
    val schoolVerification = when {
        campus.busy -> AccountVerification.CHECKING
        campus.error != null -> AccountVerification.UNAVAILABLE
        else -> AccountVerification.IDLE
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)) {
        PageTitle("账号管理", back, false)
        SettingsGroup {
            AccountRow("学校账号", "付款码 · 余额 · 账单 · 电费", Icons.Outlined.School, campus.hasSession, campus.needsLogin,
                verification = schoolVerification, retry = campus::refresh) { select("school") }
            HorizontalDivider(color = AppColors.Border.copy(alpha = .5f))
            AccountRow("趣智校园", "饮水机 · 吹风机使用码", Icons.Outlined.WaterDrop, loggedIn, lifeExpired,
                verification = life.accountVerification, retry = { life.refreshWallet() }) { select("life") }
            HorizontalDivider(color = AppColors.Border.copy(alpha = .5f))
            AccountRow("趣智后勤热水", "洗浴使用码", Icons.Outlined.Shower, logistics.isQzhqLoggedIn, logistics.qzhqSessionExpired,
                verification = logistics.accountVerification, retry = { logistics.validateQzhqSession(force = true) }) { select("logistics") }
        }
        if (BuildConfig.DEBUG) {
            Spacer(Modifier.height(20.dp))
            SettingsGroup { SettingsRow("测试工具", Icons.Outlined.Build, "开发调试", action = openTestTools) }
        }
    }
}

@Composable internal fun AccountRow(title: String, purpose: String, icon: ImageVector, connected: Boolean,
    expired: Boolean = false, enabled: Boolean = true, showProgress: Boolean = false,
    verification: AccountVerification = AccountVerification.IDLE, retry: (() -> Unit)? = null, action: () -> Unit) {
    val context = LocalContext.current
    val signedIn = connected && !expired
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { HapticHelper.tick(context); action() }
        .padding(horizontal = if (showProgress) 14.dp else 0.dp, vertical = if (showProgress) 13.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (showProgress) {
            val highlight by animateColorAsState(
                if (signedIn) AppColors.ActiveBg else AppColors.Accent.copy(alpha = .08f), label = "accountLoginProgress")
            Box(Modifier.size(36.dp).background(highlight, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(20.dp), tint = AppColors.Accent)
            }
        } else {
            Icon(icon, null, Modifier.size(23.dp), tint = AppColors.Accent)
        }
        Column(Modifier.weight(1f).padding(horizontal = 13.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(purpose, fontSize = 12.sp, color = AppColors.TextSecondary, modifier = Modifier.padding(top = 5.dp))
        }
        val status = if (expired && showProgress) "重新登录" else accountVerificationLabel(connected, expired, verification)
        Column(horizontalAlignment = Alignment.End) {
            Text(status, fontSize = 12.sp, color = if (signedIn && !showProgress) AppColors.TextSecondary else AppColors.Accent)
            if (signedIn && verification == AccountVerification.UNAVAILABLE && retry != null) {
                TextButton(onClick = retry) { Text("重试验证", fontSize = 12.sp) }
            }
        }
        Icon(if (showProgress && signedIn) Icons.Outlined.Check else Icons.Outlined.ChevronRight, null,
            Modifier.size(18.dp), tint = if (showProgress && signedIn) AppColors.Accent else AppColors.TextSecondary)
    }
}
