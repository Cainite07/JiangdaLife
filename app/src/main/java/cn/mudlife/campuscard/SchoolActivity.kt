package cn.mudlife.campuscard

import cn.mudlife.app.utils.PrefsHelper
import cn.mudlife.app.utils.WebResourceCache
import cn.mudlife.app.BuildConfig
import cn.mudlife.app.ui.PageTitle

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import org.json.JSONObject
import org.json.JSONTokener
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Authentication is the only school page shown. Wallet, code and amount UI are native.
 * Official payment scripts remain the transaction transport; their keys are not copied. */
class SchoolActivity : ComponentActivity() {
    private lateinit var session: SessionStore
    private val api by lazy { SchoolApi(session) }
    private lateinit var browser: WebView
    private val handler = Handler(Looper.getMainLooper())
    private var stage by mutableStateOf("正在连接学校认证…")
    private var failure by mutableStateOf(false)
    private var payment = false
    private var creationStarted = false
    private var payStarted = false
    private var handedToWechat = false
    private var paymentConfirmed = false
    private var reconciling by mutableStateOf(false)
    private var reconciliationJob: Job? = null
    private var authFinished = false
    private val cardLogin get() = !payment
    private var loginPhase by mutableStateOf("连接校园卡入口")
    private var phaseSince = SystemClock.elapsedRealtime()
    private var phaseSeconds by mutableIntStateOf(0)
    private enum class CardPage { LOADING, EMPTY, VISIBLE }
    private var cardPage by mutableStateOf<CardPage?>(null)
    private var cardAssetFailed by mutableStateOf(false)
    private var observedEmptyCard by mutableStateOf(false)
    private lateinit var recovery: CardLoginRecovery
    private var sawReturnInDocument = false
    private var resourceCount = -1
    private var manualRecovery by mutableStateOf(false)
    private var loginWatch: Job? = null
    private var loginGeneration = 0
    private var awaitingCheck = false
    private var checks = 0
    private var referer = SchoolApi.ORIGIN + "/"
    private var active = false
    private var fen = 0L
    private var account = ""
    private var target = ""
    private var electric = false
    private var electricDorm: Dorm? = null
    private var quantity = ""
    private var electricQuote: JSONObject? = null
    private var electricPrice = ""
    private var electricReview by mutableStateOf(false)
    private var electricNotice = ""

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val palette = PrefsHelper.appearance(this).colors(this)
        window.setBackgroundDrawable(ColorDrawable(palette.Background.toArgb()))
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !palette.isDark
            isAppearanceLightNavigationBars = !palette.isDark
        }
        session = SessionStore(this)
        if (!session.storageAvailable) {
            android.widget.Toast.makeText(this, SCHOOL_STORAGE_UNAVAILABLE, android.widget.Toast.LENGTH_LONG).show()
            finish()
            return
        }
        electric = intent.getStringExtra("mode") == "electric"
        payment = electric || intent.getStringExtra("mode") == "payment"
        electricDorm = runCatching { Dorm.parse(JSONObject(intent.getStringExtra("dorm").orEmpty())) }.getOrNull()
        quantity = intent.getStringExtra("quantity").orEmpty()
        electricNotice = intent.getStringExtra("notice").orEmpty()
        fen = intent.getLongExtra("fen", 0)
        if (fen <= 0 && session.pendingCheckout.isNotBlank()) fen = session.pendingFen
        if (cardLogin) recovery = CardLoginRecovery(state?.getBoolean("cardAutomaticRecovery") == true)
        account = state?.getString("paymentAccount") ?: intent.getStringExtra("account") ?: session.paymentAccount
        target = intent.getStringExtra("target").orEmpty()
        creationStarted = state?.getBoolean("creationStarted") ?: false
        payStarted = state?.getBoolean("payStarted") ?: false
        handedToWechat = payStarted || state?.getBoolean("handedToWechat") == true
        paymentConfirmed = state?.getBoolean("paymentConfirmed") ?: false
        browser = createBrowser()
        setContent { CampusTheme {
            androidx.activity.compose.BackHandler { close() }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().systemBarsPadding()) {
                    PageTitle(if (electric) "电费充值" else if (payment) "校园卡充值" else "登录学校账号",
                        back = ::close)
                    if (!payment) {
                        if (failure || cardAssetFailed || manualRecovery) {
                            if (cardAssetFailed) Text("校园卡页面加载失败", fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 24.dp))
                            TextButton(onClick = ::continueCardLogin, modifier = Modifier.padding(start = 12.dp)) {
                                Text("重新连接校园卡")
                            }
                        } else if (cardPage == CardPage.LOADING) {
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp))
                        }
                        if (failure) Text(stage, Modifier.padding(24.dp))
                        else Box(Modifier.fillMaxWidth().weight(1f)) {
                            AndroidView(factory = { browser }, modifier = Modifier.fillMaxSize())
                            if (cardLogin && observedEmptyCard && phaseSeconds >= 3 && !manualRecovery) {
                                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
                                    Text("正在加载校园卡", Modifier.padding(top = 12.dp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    } else {
                        AndroidView(factory = { browser }, modifier = Modifier.size(1.dp).alpha(0f))
                        if (electricReview && !failure) {
                            electricDorm?.let { dorm ->
                                ElectricRechargeReview(dorm, quantity, fen, electricNotice, ::submitElectric)
                            }
                        } else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp)) {
                            if (fen > 0) Text("¥ ${Money.yuan(fen)}", fontSize = 32.sp, modifier = Modifier.padding(top = 30.dp, bottom = 20.dp))
                            Text(stage, fontSize = 15.sp, lineHeight = 25.sp)
                            if (!failure && (!handedToWechat || reconciling)) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 22.dp))
                            if (failure || handedToWechat) Button(onClick = ::close, modifier = Modifier.padding(top = 24.dp)) { Text(if (electric) "返回电费页" else "返回卡包核对余额") }
                            if (handedToWechat && !paymentConfirmed && !reconciling) TextButton(onClick = ::reconcilePayment) { Text(if (electric) "核对支付与入账" else "再次核对支付结果") }
                        }
                    }
                }
            }
        } }
        if (!payment) browser.loadUrl(loginUrl())
        else when {
            account.isBlank() || account != session.paymentAccount -> fail("请返回卡包，重新确认付款账户")
            session.pendingCheckout.isNotBlank() && !session.ownsPendingPayment -> fail("无法确认原订单所属校园卡，请先核对学校流水")
            paymentConfirmed -> if (!electric) close() else { stage = PaymentPolicy.message(PaymentState.CREDITED); handedToWechat = true }
            session.pendingCheckout.isNotBlank() && (session.pendingFen != fen || electric != (session.pendingKind == "electric")) ->
                fail("已有另一笔充值，请返回核对原订单")
            handedToWechat -> stage = "正在核对原订单…"
            electric && session.pendingKind == "electric" && session.pendingOrderId.isNotBlank() -> {
                creationStarted = true
                if (session.canResumeElectric) prepareElectric() else handedToWechat = true
            }
            Navigation.checkout(session.pendingCheckout) -> { creationStarted = true; browser.loadUrl(session.pendingCheckout) }
            session.pendingCheckout.isNotBlank() || creationStarted -> fail("上次充值的状态尚不确定，已停止重复创建订单。请先核对学校充值记录。")
            electric && electricDorm != null && fen > 0 && session.hasSession && ElectricPolicy.validQuantity(quantity) -> prepareElectric()
            electric || fen <= 0 || account.isBlank() || !session.hasSession -> fail("充值信息不完整，请返回卡包重新确认")
            else -> prepareRecharge()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createBrowser() = WebView(this).apply {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.setSupportMultipleWindows(false)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        webChromeClient = object : WebChromeClient() {
            // Official payment scripts log request objects; do not send them to logcat.
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?) = true
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (payment && Navigation.wechat(url)) { openWechat(url); return true }
                if (!Navigation.web(url)) { if (request.isForMainFrame) fail("学校跳转到了尚未支持的服务，请返回后重试"); return true }
                if (payment && request.isForMainFrame && request.url.host == "wx.tenpay.com") {
                    view.loadUrl(url, mapOf("Referer" to referer)); return true
                }
                return false
            }
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (payment && Navigation.wechat(url)) { view.stopLoading(); openWechat(url!!); return }
                if (!Navigation.web(url)) { view.stopLoading(); fail("学校页面暂时无法打开"); return }
                val uri = Uri.parse(url)
                if (cardLogin) {
                    loginGeneration++
                    awaitingCheck = false
                    resetCardObservation()
                    sawReturnInDocument = isLoginTransit(uri)
                    phaseSince = SystemClock.elapsedRealtime()
                    phaseSeconds = 0
                    updateLoginPhase(uri)
                }
                if (uri.host in setOf("ykt.ujs.edu.cn", "ecardpay.ujs.edu.cn")) referer = "https://${uri.host}/"
                val checkout = if (payment && creationStarted) Navigation.checkoutReference(url) else null
                if (checkout != null) {
                    val route = if (electric) "electric" else url!!
                    if (account != session.paymentAccount || !session.recordPaymentRoute(route, checkout.orderId)) {
                        view.stopLoading()
                        fail("充值订单已变化，请返回核对原订单")
                        return
                    }
                    checks = 0
                }
                handler.removeCallbacksAndMessages(null)
            }
            override fun onPageFinished(view: WebView, url: String?) {
                WebResourceCache.trimIfOversized(view)
                if (failure || isFinishing || isDestroyed || !Navigation.web(url)) return
                val u = Uri.parse(url)
                if (cardLogin) checkCardLogin()
                else if (!payment && u.host == "ykt.ujs.edu.cn" && u.path?.startsWith("/plat/") == true && u.path != "/plat/login") collectSession()
                else if (payment && u.host == "ykt.ujs.edu.cn" && u.path?.startsWith("/campus-card/cardRecharge") == true) submitWhenReady()
                else if (payment && Navigation.checkout(url)) payWhenReady()
                else if (electric && u.host == "ykt.ujs.edu.cn" && u.path?.startsWith("/charge-app") == true) electricTick()
                else if (payment && u.host == "pass.ujs.edu.cn") fail("学校要求更新认证，请返回账户页更新登录后再继续")
            }
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) { handler.cancel(); fail("学校的安全连接未能确认，请稍后重试") }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) fail("学校连接暂时不可用，已保留本机登录状态")
                else noteCardAssetFailure(view, request)
            }
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (!cardLogin) return
                if (request.isForMainFrame) fail("学校页面暂时无法打开（HTTP ${response.statusCode}），已保留本机登录状态")
                else noteCardAssetFailure(view, request)
            }
            override fun onFormResubmission(view: WebView, dontResend: Message, resend: Message) {
                dontResend.sendToTarget()
                fail(if (cardLogin) "认证表单已提交，可从校园卡入口继续。" else "已阻止重复提交，请先核对充值记录")
            }
        }
    }

    private fun collectSession() {
        if (authFinished || failure || !active || Uri.parse(browser.url).host != "ykt.ujs.edu.cn") return
        browser.evaluateJavascript("JSON.stringify({token:sessionStorage.getItem('access_token')||''})") { raw ->
            if (authFinished || isFinishing || isDestroyed) return@evaluateJavascript
            val value = decodeResult(raw)?.optString("token").orEmpty()
            if (value.isNotBlank()) {
                finishSchoolLogin(value)
            } else if (++checks < 40) handler.postDelayed(::collectSession, 500)
        }
    }

    private fun finishSchoolLogin(value: String) {
        try {
            session.save(value); CookieManager.getInstance().flush(); authFinished = true
            setResult(RESULT_OK); finish()
        } catch (_: Exception) { fail("登录成功，但无法安全保存到本机。请稍后重试，未保存账号密码。") }
    }

    private fun isCardPage(uri: Uri?) = uri?.scheme == "https" && uri.authority == "ykt.ujs.edu.cn" &&
        (uri.path == "/plat" || uri.path.orEmpty().startsWith("/plat/"))

    // The university's CAS GET below returns to this specific landing page. Other
    // /plat pages can contain login, challenge or account-switching UI.
    private fun isReturnRoot(uri: Uri?) = isCardPage(uri) &&
        uri?.path?.trimEnd('/') == "/plat" && uri.fragment.orEmpty().trim('/') == ""

    private fun isLoginTransit(uri: Uri?) = isReturnRoot(uri) && uri?.getQueryParameter("name") == "loginTransit"

    private fun resetCardObservation() {
        recovery.resetObservation()
        cardPage = null
        observedEmptyCard = false
        cardAssetFailed = false
        manualRecovery = false
        resourceCount = -1
    }

    private fun noteCardAssetFailure(view: WebView, request: WebResourceRequest) {
        if (!cardLogin || !isCardPage(view.url?.let(Uri::parse)) || !isCardPage(request.url)) return
        val filename = request.url.lastPathSegment.orEmpty()
        // Optional lazy chunks and decorative resources cannot prove the app failed to start.
        if (filename.substringBefore('.') in setOf("app", "chunk-vendors") &&
            filename.substringAfterLast('.') in setOf("js", "css")) cardAssetFailed = true
    }

    private fun updateLoginPhase(uri: Uri?) {
        val onCard = isCardPage(uri)
        if (onCard && cardPage == null) cardPage = CardPage.LOADING
        if (!onCard) {
            cardPage = null
            observedEmptyCard = false
        }
        val phase = when {
            uri?.host == "pass.ujs.edu.cn" -> "学校统一身份认证"
            onCard -> "校园卡页面"
            uri?.host == "ykt.ujs.edu.cn" -> "校园卡认证跳转"
            else -> "连接学校服务"
        }
        if (phase != loginPhase) {
            loginPhase = phase
            phaseSince = SystemClock.elapsedRealtime()
            phaseSeconds = 0
        }
    }

    private fun continueCardLogin() {
        if (!cardLogin || authFinished) return
        loginGeneration++
        awaitingCheck = false
        browser.stopLoading()
        failure = false
        resetCardObservation()
        sawReturnInDocument = false
        phaseSince = SystemClock.elapsedRealtime()
        phaseSeconds = 0
        loginPhase = "连接校园卡入口"
        // Use a new GET at the university's normal entry. Never reload a submitted POST.
        browser.loadUrl(loginUrl())
    }

    private fun checkCardLogin() {
        if (!cardLogin || !active || authFinished || failure || isFinishing || isDestroyed) return
        val uri = browser.url?.let(Uri::parse)
        if (uri != null) updateLoginPhase(uri)
        phaseSeconds = ((SystemClock.elapsedRealtime() - phaseSince) / 1000).toInt()
        if (!isCardPage(uri)) {
            sawReturnInDocument = false
            recovery.resetObservation()
            manualRecovery = false
            return
        }
        if (isLoginTransit(uri)) sawReturnInDocument = true
        if (!isReturnRoot(uri)) sawReturnInDocument = false
        if (awaitingCheck) return
        val page = loginGeneration
        awaitingCheck = true
        // Check the campus card's own session after an SPA navigation. The IdP form is never inspected.
        browser.evaluateJavascript("""(() => {
            if (location.origin !== 'https://ykt.ujs.edu.cn' || !/^\/plat(?:\/|$)/.test(location.pathname)) return null;
            const token = sessionStorage.getItem('access_token') || '';
            if (token) return JSON.stringify({token});
            // The school can mount verification dialogs outside its main #app element.
            const area = document.body;
            const visible = el => (!el.checkVisibility || el.checkVisibility({checkVisibilityCSS:true, checkOpacity:true}))
                && el.getClientRects().length && el.getBoundingClientRect().height > 1;
            let content = false;
            if (area) {
                // Only use element and text layout, without reading any form values or page text.
                content = Array.from(area.querySelectorAll('input:not([type=hidden]),textarea,select,button,img,svg,canvas,iframe,a[href],[contenteditable],[role=dialog]'))
                    .some(visible);
                if (!content) {
                    const text = document.createTreeWalker(area, NodeFilter.SHOW_TEXT);
                    const range = document.createRange();
                    for (let node = text.nextNode(); node; node = text.nextNode()) {
                        const el = node.parentElement;
                        if (!el || el.closest('script,style,noscript,textarea,select,[hidden]') || !visible(el)) continue;
                        range.selectNodeContents(node);
                        if (Array.from(range.getClientRects()).some(r => r.width > 1 && r.height > 1)) { content = true; break; }
                    }
                }
            }
            const root = location.pathname === '/plat' || location.pathname === '/plat/';
            const safeRoot = root && ['', '#', '#/'].includes(location.hash);
            return JSON.stringify({content, safeRoot, complete: document.readyState === 'complete',
                resources: performance.getEntriesByType('resource').length});
        })()""") { raw ->
            if (page != loginGeneration) return@evaluateJavascript
            awaitingCheck = false
            if (!active || authFinished || failure || isFinishing || isDestroyed) return@evaluateJavascript
            val result = decodeResult(raw)
            if (result == null || browser.url?.let(Uri::parse) != uri) {
                recovery.resetObservation()
                observedEmptyCard = false
                manualRecovery = false
                return@evaluateJavascript
            }
            val token = result.optString("token")
            if (token.isNotBlank()) {
                finishSchoolLogin(token)
                return@evaluateJavascript
            }
            observedEmptyCard = !result.optBoolean("content")
            cardPage = when {
                !observedEmptyCard -> CardPage.VISIBLE
                result.optBoolean("complete") -> CardPage.EMPTY
                else -> CardPage.LOADING
            }
            val loaded = result.optInt("resources", -1)
            if (loaded != resourceCount) recovery.resetObservation()
            resourceCount = loaded
            val canRecover = sawReturnInDocument && isReturnRoot(uri) && result.optBoolean("safeRoot")
            val observation = when {
                !observedEmptyCard -> CardLoginRecovery.Observation.UNCONFIRMED
                cardAssetFailed -> CardLoginRecovery.Observation.FAILED_REQUIRED_ASSET_EMPTY
                cardPage == CardPage.EMPTY -> CardLoginRecovery.Observation.COMPLETE_EMPTY
                else -> CardLoginRecovery.Observation.UNCONFIRMED
            }
            val action = recovery.observe(SystemClock.elapsedRealtime(), canRecover, observation)
            manualRecovery = action == CardLoginRecovery.Action.OFFER_MANUAL
            if (action == CardLoginRecovery.Action.REOPEN) continueCardLogin()
        }
    }

    private fun prepareRecharge() {
        stage = "正在准备学校支付服务…"
        val destination = SchoolApi.ORIGIN + "/campus-card/cardRecharge/"
        val token = quote(session.token)
        val html = "<!doctype html><meta charset=utf-8><script>sessionStorage.setItem('access_token',$token);sessionStorage.setItem('token_type','bearer');sessionStorage.setItem('agentType','h5');location.replace(${quote(destination)});</script>"
        browser.loadDataWithBaseURL(SchoolApi.ORIGIN + "/", html, "text/html", "UTF-8", null)
    }

    private fun submitWhenReady() {
        if (creationStarted || failure || !active) return
        if (++checks > 60) { fail("学校充值服务准备超时，尚未提交订单"); return }
        val expression = """
            (()=>{if(location.origin!==${quote(SchoolApi.ORIGIN)})return 'wrong_origin';
            const nodes=[document.querySelector('#app')?.__vue__];let vm;
            while(nodes.length){const x=nodes.shift();if(!x)continue;if(typeof x.confirm==='function'&&x.amountOptions&&Array.isArray(x.accountList)){vm=x;break}nodes.push(...(x.${'$'}children||[]))}
            if(!vm||!vm.accountList.length||vm.feeitemErrorMsg===null)return 'wait';
            const matches=vm.accountList.filter(x=>String(x.account)===${quote(account)}&&String(x.myID)===${quote(target)});
            if(matches.length!==1)return 'account_unavailable';
            const entry=matches[0];if(!entry.myIsRecharge)return 'account_blocked';
            vm.accountValue=entry.myID;vm.accountObj={...entry};
            vm.amountOptions.amount=${quote(Money.yuan(fen))};vm.amountValue={number:${Money.yuan(fen)},money:${quote(Money.yuan(fen))}};
            const options=vm.amountOptions,amount=vm.amountValue.number;
            if((options.minAmount&&amount<Number(options.minAmount))||(options.maxAmount&&amount>Number(options.maxAmount))||(options.onlyInt&&!Number.isInteger(amount)))return 'amount_rejected';
            if(!options.isEnter&&!(options.selectLayout||[]).some(x=>Number(x)===amount))return 'amount_rejected';
            if(!vm.allowRecharge||vm.btnLoad)return 'not_ready';
            window.__mudConfirm=()=>{
              if(vm._isDestroyed||vm.btnLoad||!vm.allowRecharge||String(vm.accountValue)!==String(entry.myID)||Number(vm.amountValue.number)!==Number(amount))return false;
              vm.confirm();return true;
            };
            return 'ready';})()
        """.trimIndent()
        browser.evaluateJavascript(expression) { raw ->
            if (creationStarted || failure || isFinishing || isDestroyed || !active) return@evaluateJavascript
            val result = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
            when (result) {
                "wait", "not_ready" -> handler.postDelayed(::submitWhenReady, 500)
                "ready" -> {
                    // Reserve before calling the official function. Rotation/process death cannot replay it.
                    if (!session.beginPayment(account, "card", fen)) { fail("无法保存当前账户的订单，请先核对已有订单"); return@evaluateJavascript }
                    creationStarted = true
                    stage = "正在创建学校充值订单，请勿重复操作…"
                    browser.evaluateJavascript("typeof window.__mudConfirm==='function'&&window.__mudConfirm()") { submitted ->
                        if (submitted == "false") orderNotSubmitted("充值信息已变化，尚未创建订单。")
                    }
                }
                else -> fail("学校未允许这个账户或金额充值，尚未创建订单。请返回核对。")
            }
        }
    }

    private fun prepareElectric() {
        stage = if (creationStarted) "正在恢复原电费订单…" else "正在核对宿舍和电费金额…"
        if (!creationStarted) {
            val dorm = requireNotNull(electricDorm)
            lifecycleScope.launch {
                try {
                    val data = api.electricData(ElectricPolicy.keys.size, dorm.fields())
                    val message = data.clean("tipinfo")
                    when {
                        message.isNotBlank() -> fail("${SchoolApi.safeMessage(message)}。尚未创建订单。")
                        data.optBoolean("notPay") -> fail("学校返回该宿舍暂不可充值，尚未创建订单。")
                        data.optBoolean("reconfirm") || (data.optJSONArray("paidData")?.length() ?: 0) > 0 ->
                            fail("学校要求在缴费页核对额外信息，尚未创建订单。请使用学校缴费入口。")
                        data.optJSONObject("data")?.length()?.let { it > 0 } != true ->
                            fail("学校未返回该宿舍的缴费信息，尚未创建订单。")
                        else -> {
                            electricQuote = data
                            electricTick()
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: LoginExpired) {
                    fail("学校登录已过期，请返回重新登录。尚未创建订单。")
                } catch (_: Exception) {
                    fail("暂时无法查询学校的宿舍缴费信息，尚未创建订单。")
                }
            }
        }
        val destination = SchoolApi.ORIGIN + "/charge/feeitem/toAppitem?feeitemid=408&synAccessSource=h5&synjones-auth=" + Uri.encode("bearer " + session.token)
        val html = "<!doctype html><meta charset=utf-8><script>sessionStorage.setItem('access_token',${quote(session.token)});sessionStorage.setItem('token_type','bearer');sessionStorage.setItem('agentType','h5');sessionStorage.removeItem('orderid');location.replace(${quote(destination)});</script>"
        browser.loadDataWithBaseURL(SchoolApi.ORIGIN + "/", html, "text/html", "UTF-8", null)
    }
    private fun electricTick() {
        if (failure || handedToWechat || !active || isFinishing || isDestroyed || payStarted || electricReview) return
        val uri = browser.url?.let(Uri::parse) ?: return
        if (uri.host != "ykt.ujs.edu.cn" || uri.path?.startsWith("/charge-app") != true) return
        handler.removeCallbacksAndMessages(null)
        if (++checks > 120) { fail(if (creationStarted) "电费订单状态待核对，已保留记录，请勿重复下单" else "电费服务准备超时，尚未创建订单"); return }
        val d = electricDorm
        val savedOrder = session.pendingOrderId
        val fields = JSONObject(d?.fields() ?: emptyMap<String, String>()).put("feeitemid", "408").put("type", "IEC").put("level", 4)
        val roomTitle = d?.title?.replace(" · ", " ").orEmpty()
        val data = electricQuote?.optJSONObject("data")?.toString()
        val expression = """
            (()=>{if(location.origin!==${quote(SchoolApi.ORIGIN)})return {state:'mismatch'};
            const q=[document.querySelector('#app')?.__vue__];let p,c;while(q.length){const v=q.shift();if(!v)continue;if(typeof v.placeOrder==='function'&&v.batteryParams)p=v;if(typeof v.toPay==='function'&&Array.isArray(v.pay)&&v.orders)c=v;q.push(...(v.${'$'}children||[]))}
            if(c){if(!${creationStarted})return {state:'mismatch'};
              const id=String(c.orderid||sessionStorage.getItem('orderid')||'');if(!id)return {state:'wait'};
              if(${quote(savedOrder)}&&id!==${quote(savedOrder)})return {state:'mismatch'};
              if(!c.orders||!c.orders.orderid&&!c.orders.tranamt)return {state:'wait'};
              if(c.orders.orderid&&String(c.orders.orderid)!==id)return {state:'mismatch'};
              if(Number(c.orders.tranamt).toFixed(2)!==${quote(Money.yuan(fen))})return {state:'mismatch'};
              if(String(c.orders.status)!=='0')return {state:'check',id};
              const methods=c.pay.filter(x=>String(x.remark||'').includes('weixin')||x.name==='微信');if(!methods.length)return {state:'wait'};if(methods.length!==1)return {state:'unsupported'};
              if(!c.payment||c.payment.payid!==methods[0].payid){c.change(methods[0].payid,methods[0].name);return {state:'wait',id}}
              if(c.isLoading)return {state:'wait',id};
              window.__mudPay=()=>{
                if(c._isDestroyed||c.isLoading||c.payment?.payid!==methods[0].payid||String(c.orders.status)!=='0')return false;
                if(c.orders.orderid&&String(c.orders.orderid)!==id)return false;
                if(String(c.orderid||sessionStorage.getItem('orderid'))!==id||Number(c.orders.tranamt).toFixed(2)!==${quote(Money.yuan(fen))})return false;
                c.toPay();return true;
              };
              return {state:'cashier',id};}
            if(${quote(savedOrder)}){const root=document.querySelector('#app')?.__vue__;if(!root?.${'$'}router)return {state:'wait'};if(!window.__mudResume){window.__mudResume=true;sessionStorage.setItem('orderid',${quote(savedOrder)});root.${'$'}router.replace({name:'confirmPay'})}return {state:'wait'}}
            if(${creationStarted}){const id=sessionStorage.getItem('orderid')||'';return {state:'wait',id}}
            const payload=JSON.parse(${quote(data ?: "null")});
            if(!payload||!p||String(p.feeitem?.feeitemid)!=='408'||!p.isEleric?.default||p.isBtnLoading)return {state:'wait'};
            const priceOverride=${quote(electricQuote?.clean("customPrice").orEmpty())};
            const schoolPrice=p.feeitem.price;
            const minimum=${quote(electricQuote?.clean("minMoney").orEmpty())};
            const fixed=${quote(electricQuote?.clean("money").orEmpty())};
            const expected=${quote(Money.yuan(fen))};
            const qty=${quote(quantity)};
            const amountMatches=()=> {
              if(!/^[1-9][0-9]{0,4}$/.test(qty)||!(Number(priceOverride||schoolPrice)>0))return false;
              if(String(p.feeitem?.feeitemid)!=='408'||(!priceOverride&&p.feeitem.price!==schoolPrice))return false;
              p.${'$'}set(p.isEleric,'unitPrice',priceOverride||schoolPrice);
              p.getEnterCount(qty);
              const amount=Number(p.paytotal.number);
              return amount.toFixed(2)===expected&&(!fixed||Number(fixed)===0||Number(fixed)===amount)
                &&(!minimum||amount>=Number(minimum))
                &&(!p.feeitem.retain_money||amount>=Number(p.feeitem.retain_money))
                &&(!p.feeitem.maxmoney||amount<=Number(p.feeitem.maxmoney));
            };
            if(!amountMatches())return {state:'mismatch'};
            window.__mudSubmitElectric=()=>{
              if(p._isDestroyed||p.isBtnLoading||!amountMatches())return false;
              p.batteryParams=$fields;
              p.third_party=JSON.stringify({...payload,myCustomInfo:'房间：'+${quote(roomTitle)}});
              p.${'$'}set(p.aboutEleric,'minMoney',minimum);
              p.notPay=false;
              p.paidData=null;
              p.choosePaidVal=[];
              p.alertData={};
              p.isNotice=true;
              p.placeOrder();
              return true;
            };
            return {state:'ready',price:String(priceOverride||schoolPrice)};})()
        """.trimIndent()
        browser.evaluateJavascript(expression) { raw ->
            if (failure || handedToWechat || !active || isFinishing || isDestroyed || payStarted || electricReview) return@evaluateJavascript
            val r = runCatching { JSONObject(raw) }.getOrNull()
            val id = r?.optString("id").orEmpty()
            if (id.isNotBlank() && id.matches(Regex("[A-Za-z0-9_-]{1,200}"))) { session.recordPaymentRoute("electric", id) }
            when (r?.optString("state")) {
                "wait" -> handler.postDelayed(::electricTick, 500)
                "ready" -> {
                    electricPrice = r.optString("price")
                    if (!ElectricPolicy.validOrder(quantity, electricPrice, fen)) {
                        fail("电量或电价已变化，请返回重新核对。尚未创建订单。")
                        return@evaluateJavascript
                    }
                    electricReview = true
                    handler.removeCallbacksAndMessages(null)
                }
                "cashier" -> {
                    if (!session.canResumeElectric || session.pendingOrderId != id || session.pendingFen != fen) {
                        fail("电费原订单需要核对，已停止跳转微信。")
                        return@evaluateJavascript
                    }
                    startWechatPayment()
                }
                "check" -> { handedToWechat = true; reconcilePayment() }
                else -> fail("学校返回的宿舍、金额或支付方式需要重新核对，已停止提交")
            }
        }
    }

    private fun submitElectric() {
        if (!electricReview || failure || creationStarted || !active) return
        if (!session.beginPayment(account, "electric", fen, quantity, electricPrice)) {
            fail("无法保存当前账户的订单，请先核对已有订单")
            return
        }
        electricReview = false
        creationStarted = true
        checks = 0
        stage = "正在创建电费订单，请勿重复操作…"
        browser.evaluateJavascript("location.origin===${quote(SchoolApi.ORIGIN)}&&typeof window.__mudSubmitElectric==='function'&&window.__mudSubmitElectric()") { result ->
            if (result == "false") {
                orderNotSubmitted("宿舍或金额需要重新核对，尚未创建订单。")
            } else if (!failure) {
                handler.postDelayed(::electricTick, 500)
            }
        }
    }

    private fun orderNotSubmitted(message: String) {
        val kind = if (electric) "electric" else "card"
        if (session.ownsPendingPayment && account == session.paymentAccount && session.pendingKind == kind &&
            session.pendingCheckout == "creating" && session.pendingFen == fen) session.clearPending()
        fail(message)
    }

    private fun payWhenReady() {
        if (payStarted || failure || handedToWechat || !active) return
        if (++checks > 60) { fail("订单已保留，但微信支付服务准备超时，请先核对订单状态"); return }
        val order = Navigation.checkoutReference(browser.url) ?: return
        if (session.pendingOrderId != order.orderId || session.pendingFen != fen || !session.ownsPendingPayment) {
            fail("充值订单已变化，请返回核对原订单")
            return
        }
        val expected = quote(Money.yuan(fen))
        val expression = """
            (()=>{const q=[document.querySelector('#app')?.__vue__];let vm;while(q.length){const v=q.shift();if(!v)continue;if(typeof v.toPay==='function'&&Array.isArray(v.payList)&&v.orderInfo){vm=v;break}q.push(...(v.${'$'}children||[]))}
            if(!vm||!vm.payList.length||vm.loading)return 'wait';
            if(vm.orderInfo.orderid&&String(vm.orderInfo.orderid)!==${quote(order.orderId)})return 'order_mismatch';
            if(Number(vm.orderInfo.tranamt).toFixed(2)!==$expected)return 'amount_mismatch';
            const methods=vm.payList.filter(x=>x.remark==='weixin'||String(x.name||'')==='微信');
            if(methods.length!==1||vm.payid)return 'unsupported';
            vm.payMethod=methods[0];
            window.__mudPay=()=>{
              if(vm._isDestroyed||vm.loading||vm.payMethod?.payid!==methods[0].payid||Number(vm.orderInfo.tranamt).toFixed(2)!==$expected)return false;
              if(vm.orderInfo.orderid&&String(vm.orderInfo.orderid)!==${quote(order.orderId)})return false;
              vm.toPay();return true;
            };
            return 'ready';})()
        """.trimIndent()
        browser.evaluateJavascript(expression) { raw ->
            if (payStarted || failure || handedToWechat || isFinishing || isDestroyed || !active ||
                Navigation.checkoutReference(browser.url)?.orderId != order.orderId) return@evaluateJavascript
            val result = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
            when (result) {
                "wait" -> handler.postDelayed(::payWhenReady, 500)
                "ready" -> startWechatPayment()
                else -> fail("学校订单金额或支付方式需要重新核对，已停止自动跳转，订单已保留")
            }
        }
    }

    private fun startWechatPayment() {
        payStarted = true
        stage = if (electric) "正在打开微信，请核对宿舍和金额…" else "正在打开微信，请在微信中核对金额…"
        browser.evaluateJavascript("typeof window.__mudPay==='function'&&window.__mudPay()") { started ->
            if (started == "false" && !handedToWechat && !failure) fail("暂未打开微信，原订单已保留")
        }
    }

    private fun openWechat(url: String) {
        if (failure || !payStarted || !session.ownsPendingPayment || account != session.paymentAccount ||
            handedToWechat || !active || !Navigation.wechat(url)) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage("com.tencent.mm").addCategory(Intent.CATEGORY_BROWSABLE))
            handedToWechat = true; stage = "请在微信完成支付，返回后会自动核对。"
        } catch (_: ActivityNotFoundException) { fail("未找到可处理付款的微信，学校订单已保留") }
        catch (_: SecurityException) { fail("微信没有接受此次跳转，学校订单已保留") }
    }
    private fun reconcilePayment() {
        if (!active || paymentConfirmed || reconciliationJob?.isActive == true) return
        val record = PendingPayment.capture(session) ?: run { stage = "暂未取得可核对的原订单，充值记录已保留"; return }
        failure = false; reconciling = true; stage = if (electric) "正在核对支付和电费入账结果…" else "正在向学校核对支付结果…"
        reconciliationJob = lifecycleScope.launch {
            try {
                val result = api.reconcilePayment(session, record) ?: return@launch
                if (!active) return@launch
                stage = result.message
                if (result.confirmed) {
                    paymentConfirmed = true
                    if (!electric) close()
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) {
                stage = session.pendingElectricEntry?.message ?: "暂时无法向学校确认支付，原订单已保留，可稍后再次核对"
            }
            finally { reconciling = false }
        }
    }
    private fun loginUrl(): String = SchoolApi.ORIGIN + "/berserker-auth/cas/login/wisedu?targetUrl=" + Uri.encode(SchoolApi.ORIGIN + "/plat/?name=loginTransit")
    private fun decodeResult(raw: String): JSONObject? = runCatching { JSONObject(JSONTokener(raw).nextValue() as String) }.getOrNull()
    private fun quote(s: String): String = JSONObject.quote(s).replace("<", "\\u003c")
    private fun fail(message: String) { failure = true; stage = message; handler.removeCallbacksAndMessages(null) }
    private fun close() {
        if (payment) setResult(RESULT_OK, Intent().putExtra("payment_confirmed", paymentConfirmed).putExtra("payment_kind", if (electric) "electric" else "card"))
        finish()
    }
    override fun onResume() {
        super.onResume(); active = true
        if (payment && (account.isBlank() || account != session.paymentAccount)) { fail("付款账户已变化，请返回卡包"); return }
        if (payment && handedToWechat) { reconcilePayment(); return }
        if (::browser.isInitialized) {
            browser.onResume()
            val uri = browser.url?.let(Uri::parse)
            if (cardLogin) {
                loginWatch?.cancel()
                loginWatch = lifecycleScope.launch {
                    while (active && !authFinished && !isFinishing) {
                        checkCardLogin()
                        delay(1000)
                    }
                }
            }
            else if (!payment && uri?.host == "ykt.ujs.edu.cn" && uri.path?.startsWith("/plat/") == true && uri.path != "/plat/login") collectSession()
            else if (payment && Navigation.checkout(browser.url)) payWhenReady()
            else if (payment && uri?.path?.startsWith("/campus-card/cardRecharge") == true) submitWhenReady()
            else if (electric && uri?.host == "ykt.ujs.edu.cn" && uri.path?.startsWith("/charge-app") == true) electricTick()
        }
    }
    override fun onPause() {
        active = false
        if (::browser.isInitialized && cardLogin) {
            loginWatch?.cancel()
            recovery.resetObservation()
            observedEmptyCard = false
            manualRecovery = false
            loginGeneration++
            awaitingCheck = false
        }
        reconciliationJob?.cancel(); reconciling = false
        if (::browser.isInitialized) { CookieManager.getInstance().flush(); browser.onPause() }
        super.onPause()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        if (::browser.isInitialized && cardLogin) outState.putBoolean("cardAutomaticRecovery", recovery.automaticAttempted)
        if (payment) outState.putString("paymentAccount", account)
        outState.putBoolean("creationStarted", creationStarted)
        outState.putBoolean("payStarted", payStarted)
        outState.putBoolean("handedToWechat", handedToWechat)
        outState.putBoolean("paymentConfirmed", paymentConfirmed)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroy() { handler.removeCallbacksAndMessages(null); if (::browser.isInitialized) { browser.stopLoading(); browser.destroy() }; super.onDestroy() }
}
