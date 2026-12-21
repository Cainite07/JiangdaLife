package cn.mudlife.campuscard

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.mudlife.app.model.billMonthCovered
import cn.mudlife.app.model.billMonthIsFresh
import cn.mudlife.app.model.missingBillMonths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancelChildren
import java.io.IOException
import java.time.YearMonth
import org.json.JSONArray

class CampusViewModel(app: Application) : AndroidViewModel(app) {
    val session = SessionStore(app)
    private val api = SchoolApi(session)
    var startupCode by mutableStateOf(session.startupCode); private set
    var brightCode by mutableStateOf(session.brightCode); private set
    var paymentNotice by mutableStateOf<String?>(null); private set
    var returnHomeAfterRecharge by mutableStateOf(false); private set
    fun rechargeShown() { returnHomeAfterRecharge = false }
    fun dismissPaymentNotice() { paymentNotice = null }
    var paymentChecking by mutableStateOf(false); private set
    var pendingElectricEntry by mutableStateOf(session.pendingElectricEntry); private set
    fun dismissPendingOrder() {
        if (paymentChecking || !session.canDismissPending) return
        session.clearPending()
        pendingElectricEntry = null
        paymentNotice = null
    }
    private var paymentJob: Job? = null
    private var lastPaymentCheck = 0L
    var billBusy by mutableStateOf(false); private set
    var billArchiveWarning by mutableStateOf<String?>(null); private set
    private var archiveWritePending = false
    private var archiveNeedsRebuild = false
    var billError by mutableStateOf<String?>(null); private set
    var billMonth by mutableStateOf(BillPeriodPolicy.restore(session.billPeriod)); private set
    var billSyncBusy by mutableStateOf(false); private set
    var billRefreshRevision by mutableIntStateOf(0); private set
    private val billArchive by lazy { BillArchiveStore(app) }
    var allBills by mutableStateOf(emptyList<Bill>()); private set
    var billsComplete by mutableStateOf(false); private set
    private var billsOwner = ""
    private var billHistorySavedAt = 0L
    private var billMonthTimes by mutableStateOf(emptyMap<YearMonth, Long>())
    private val dirtyBillMonths = mutableMapOf<YearMonth, Int>()
    private var billRestore: Job? = null
    private var syncingBillMonth: YearMonth? = null
    private var fetchingBillMonth: YearMonth? = null
    private var manualBillRefresh = false
    private var billJob: Job? = null
    private var billForeground: CompletableDeferred<Unit>? = null
    private var billGeneration = 0
    var electricBusy by mutableStateOf(false); private set
    var electricError by mutableStateOf<String?>(null); private set
    var electricRules by mutableStateOf<ElectricRules?>(null); private set
    var electricOptions by mutableStateOf(List(ElectricPolicy.keys.size) { emptyList<ElectricOption>() }); private set
    var electricSelected by mutableStateOf(List<ElectricOption?>(ElectricPolicy.keys.size) { null }); private set
    var electricResult by mutableStateOf<ElectricResult?>(null); private set
    var favorites by mutableStateOf(readFavorites()); private set
    private var electricLoaded = false
    private var electricJob: Job? = null
    val dorm: Dorm? get() {
        val (campus, region, building, room) = electricSelected
        return Dorm(campus ?: return null, region ?: return null, building ?: return null, room ?: return null)
    }
    var hasSession by mutableStateOf(session.hasSession); private set
    var needsLogin by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var cards by mutableStateOf(emptyList<CampusCard>()); private set
    var config by mutableStateOf<SchoolConfig?>(null); private set
    var selected by mutableStateOf(session.selectedAccount); private set
    var updatedAt by mutableStateOf(0L); private set
    var methods by mutableStateOf(emptyList<CodeMethod>()); private set
    var selectedMethod by mutableStateOf(""); private set
    var code by mutableStateOf<PaymentCode?>(null); private set
    var codeSeconds by mutableStateOf(0); private set
    var codeBusy by mutableStateOf(false); private set
    var codeError by mutableStateOf<String?>(null); private set
    var rules by mutableStateOf<RechargeRules?>(null); private set
    var rulesBusy by mutableStateOf(false); private set
    var rulesError by mutableStateOf<String?>(null); private set
    private var codeJob: Job? = null
    private var codeGeneration = 0L
    private var codeVisible = false
    private var foreground = true
    private var authenticatedToken = session.token
    val currentCard get() = cards.find { it.account == selected } ?: cards.firstOrNull()

    private var refreshJob: Job? = null
    private var balanceCheck: Job? = null

    init {
        if (hasSession) {
            refresh()
            val owner = session.paymentAccount
            if (owner.isNotBlank()) {
                val saved = session.unifiedPeriod("$owner|").ifBlank { session.billPeriod }
                restoreBills(owner, BillPeriodPolicy.restore(saved))
            }
        }
    }

    fun refreshVisibleBalance() {
        if (!needsLogin && System.currentTimeMillis() - updatedAt > 3_000) refreshBalance()
    }

    fun refresh() = refreshBalance(reloadConfig = true)

    fun refreshBalance(reloadConfig: Boolean = false) {
        if (busy || !session.hasSession) return
        val requestToken = authenticatedToken
        busy = true
        refreshJob = viewModelScope.launch {
            try {
                val (freshConfig, freshCards) = coroutineScope {
                    val cardsRequest = async { api.cards(if (reloadConfig) emptyList() else cards) }
                    val settings = config?.takeUnless { reloadConfig } ?: api.config()
                    settings to cardsRequest.await()
                }
                val previousAccount = selected
                val card = freshCards.find { it.account == selected } ?: freshCards.firstOrNull()
                val account = card?.account.orEmpty()
                if (!session.selectAccount(requestToken, account, card)) return@launch
                config = freshConfig; cards = freshCards; selected = account
                pendingElectricEntry = session.pendingElectricEntry
                if (previousAccount != selected) { resetBills(); billMonth = BillPeriodPolicy.restore(session.billPeriod); resetElectric() }
                favorites = readFavorites()
                hasSession = true; needsLogin = false; error = null; updatedAt = System.currentTimeMillis()
            } catch (_: LoginExpired) {
                if (requestToken != session.token) return@launch
                needsLogin = true; error = "学校会话需要更新，本机登录记录已保留"; hideCode()
            } catch (e: IOException) {
                if (requestToken != session.token) return@launch
                error = e.takeIf { it is SchoolFailure }?.message ?: "暂时连接不上学校服务，请检查网络后重试。登录已保留。"
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (requestToken == session.token) error = "学校数据暂时无法识别，登录已保留，请稍后重试"
            }
            finally { if (requestToken == session.token) busy = false }
        }
    }
    fun authenticated(paymentConfirmed: Boolean = false) {
        if (authenticatedToken != session.token) {
            viewModelScope.coroutineContext.cancelChildren()
            resetBills(); hideCode()
            cards = emptyList(); config = null; methods = emptyList(); rules = null; rulesBusy = false
            resetElectric()
            busy = false; authenticatedToken = session.token
        }
        pendingElectricEntry = session.pendingElectricEntry
        hasSession = session.hasSession; needsLogin = false
        if (!paymentConfirmed) refresh()
    }
    fun selectCard(account: String) {
        if (!session.selectAccount(authenticatedToken, account, cards.find { it.account == account })) return
        pendingElectricEntry = session.pendingElectricEntry
        selected = account; hideCode(); methods = emptyList()
        resetBills(); billMonth = BillPeriodPolicy.restore(session.billPeriod); favorites = readFavorites(); resetElectric()
    }
    fun selectMethod(id: String) { selectedMethod = id; generateCode() }
    fun codeVisibility(visible: Boolean) {
        codeVisible = visible
        if (visible && foreground && hasSession && !needsLogin) generateCode() else hideCode()
    }
    fun pause() { foreground = false; hideCode(); paymentJob?.cancel(); paymentChecking = false }
    fun resume() {
        foreground = true
        if (codeVisible && hasSession && !needsLogin) generateCode()
        if (hasSession) refreshVisibleBalance()
        pendingElectricEntry = session.pendingElectricEntry
        if (pendingElectricEntry?.state != PaymentState.ENTRY_FAILED) checkPendingPayment()
    }
    fun checkPendingPayment(manual: Boolean = false) {
        if (!foreground || !hasSession || paymentJob?.isActive == true) return
        if (!manual && SystemClock.elapsedRealtime() - lastPaymentCheck < 5000) return
        val payment = PendingPayment.capture(session) ?: return
        lastPaymentCheck = SystemClock.elapsedRealtime(); paymentChecking = true
        paymentJob = viewModelScope.launch {
            try {
                val result = api.reconcilePayment(session, payment) ?: return@launch
                if (!foreground) return@launch
                if (result.confirmed) confirmedPayment(payment.kind)
                else paymentNotice = result.message
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                if (payment.matches(session)) paymentNotice = session.pendingElectricEntry?.message
                    ?: featureFailure(e, "暂时无法核对支付，原订单已保留")
            } finally {
                pendingElectricEntry = session.pendingElectricEntry
                paymentChecking = false
            }
        }
    }
    fun confirmedPayment(kind: String) {
        pendingElectricEntry = null
        paymentNotice = PaymentPolicy.message(if (kind == "electric") PaymentState.CREDITED else PaymentState.PAID)
        val owner = session.paymentAccount
        if (owner.isNotBlank()) {
            if (owner != billsOwner) { resetBills(); billsOwner = owner }
            billRefreshRevision++
            dirtyBillMonths[YearMonth.now()] = billRefreshRevision
        }
        if (kind == "card") returnHomeAfterRecharge = true
        if (kind == "card" && owner.isNotBlank()) {
            val before = currentCard?.balance(config?.accountType.orEmpty())
            balanceCheck?.cancel()
            balanceCheck = viewModelScope.launch {
                // Don't count an older in-flight request as the post-payment query.
                refreshJob?.join()
                for (wait in listOf(0L, 1_500L, 3_000L)) {
                    delay(wait)
                    if (needsLogin || session.paymentAccount != owner) break
                    refreshBalance()
                    refreshJob?.join()
                    val card = currentCard ?: break
                    if (card.account != owner || card.balance(config?.accountType.orEmpty()) != before) break
                }
            }
        } else {
            refresh()
            if (kind == "electric" && dorm != null) refreshElectric()
        }
    }
    private fun hideCode() { codeGeneration++; codeJob?.cancel(); codeJob = null; code = null; codeSeconds = 0; codeBusy = false }

    fun generateCode() {
        hideCode()
        if (!codeVisible || !foreground || !hasSession || needsLogin) return
        val generation = codeGeneration
        codeJob = viewModelScope.launch {
            try {
                while (codeVisible && foreground) {
                    codeBusy = true; codeError = null
                    methods = api.methods().filter { it.account == currentCard?.account && it.available }
                    val method = methods.find { it.id == selectedMethod } ?: methods.firstOrNull()
                        ?: throw SchoolFailure("学校暂未提供此卡的可用付款方式")
                    selectedMethod = method.id
                    val started = SystemClock.elapsedRealtime()
                    val fresh = api.code(method, config?.codeRefreshSeconds ?: 60)
                    val deadline = started + fresh.validSeconds * 1000L - 1500L
                    if (deadline <= SystemClock.elapsedRealtime()) throw SchoolFailure("付款码已过期，请重新刷新")
                    code = fresh; codeBusy = false
                    while (foreground && codeVisible) {
                        codeSeconds = ((deadline - SystemClock.elapsedRealtime()) / 1000L).toInt().coerceAtLeast(0)
                        if (codeSeconds <= 0) break
                        delay(1000)
                    }
                    code = null
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { codeError = featureFailure(e, "付款码加载失败，请稍后重试") }
            finally { if (generation == codeGeneration) { codeBusy = false; code = null; codeSeconds = 0 } }
        }
    }
    fun loadRechargeRules() {
        if (rulesBusy) return
        val fee = config?.feeItem?.takeIf { it.isNotBlank() } ?: return
        rulesBusy = true; rulesError = null; rules = null
        viewModelScope.launch {
            try { rules = api.rechargeRules(fee) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { rulesError = featureFailure(e, "充值规则暂时无法获取，请稍后重试") }
            finally { rulesBusy = false }
        }
    }
    fun updateStartupCode(value: Boolean) { startupCode = value; session.startupCode = value }
    fun updateBrightCode(value: Boolean) { brightCode = value; session.brightCode = value }
    fun enterBills(month: YearMonth?) = syncBills(month, false)
    fun refreshBills(month: YearMonth?) = syncBills(month, true)
    fun billMonthComplete(month: YearMonth?): Boolean {
        val current = YearMonth.now()
        val selected = month ?: current
        val savedAt = billMonthTimes[selected] ?: billHistorySavedAt
        return billMonthCovered(selected, current, savedAt) &&
            (month != null || billsComplete && missingBillMonths(current, billHistorySavedAt, billMonthTimes).isEmpty())
    }
    fun hasBillCache(month: YearMonth?) = billsComplete || if (month == null) billMonthTimes.isNotEmpty() else month in billMonthTimes

    // One local read per verified card. Entering the page shares the in-flight read.
    private fun restoreBills(owner: String, month: YearMonth?): Job {
        if (owner != billsOwner) { resetBills(); billsOwner = owner }
        billRestore?.let { return it }
        return viewModelScope.launch {
            fun publish(stored: BillArchive) {
                if (owner != billsOwner || owner != session.paymentAccount) return
                allBills = stored.records
                billHistorySavedAt = stored.savedAt
                billsComplete = stored.savedAt > 0
                billMonthTimes = stored.months
            }
            try {
                billArchive.read(owner, month) { preview ->
                    withContext(Dispatchers.Main.immediate) { publish(preview) }
                }?.let(::publish)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (owner == billsOwner && owner == session.paymentAccount) {
                    archiveNeedsRebuild = true
                    billArchiveWarning = "本机学校账单缓存暂不可读，正在重新同步"
                }
            }
        }.also { billRestore = it }
    }

    private fun syncBills(month: YearMonth?, force: Boolean): Job? {
        val owner = session.paymentAccount
        if (!hasSession || owner.isBlank() || needsLogin) return null
        val restore = restoreBills(owner, month)
        val currentMonth = YearMonth.now()
        val selected = month ?: currentMonth
        val dirty = dirtyBillMonths.keys.toList()
        val target = (if (force) listOf(selected) else dirty + selected).distinct()
        if (billJob?.isActive == true && syncingBillMonth == selected && !force && dirty.isEmpty()) return billForeground
        if (billJob?.isActive == true && syncingBillMonth == selected && fetchingBillMonth == selected && force) {
            manualBillRefresh = true
            return billForeground
        }
        billJob?.cancel()
        billForeground?.complete(Unit)
        syncingBillMonth = selected
        fetchingBillMonth = null
        manualBillRefresh = force
        val generation = ++billGeneration
        billSyncBusy = true; billBusy = !hasBillCache(month); billError = null
        val foreground = CompletableDeferred<Unit>()
        billForeground = foreground
        billJob = viewModelScope.launch {
            try {
                restore.join()
                ensureBillOwner(owner, generation)
                billBusy = !hasBillCache(month)
                var savedDuringSync = false
                suspend fun syncMonth(requested: YearMonth) {
                    val revision = dirtyBillMonths[requested]
                    val savedAt = billMonthTimes[requested] ?: billHistorySavedAt
                    if (!force && revision == null && billMonthIsFresh(requested, currentMonth, savedAt, System.currentTimeMillis())) return
                    fetchingBillMonth = requested
                    val fresh = fetchBillPages(requested)
                    ensureBillOwner(owner, generation)
                    fetchingBillMonth = null
                    val prefix = requested.toString()
                    if (fresh.any { !it.time.startsWith(prefix) }) throw SchoolFailure("学校返回了其他月份的账单，请稍后重试")
                    allBills = (allBills.filterNot { it.time.startsWith(prefix) } + fresh).sortedByDescending { it.time }
                    billMonthTimes = billMonthTimes + (requested to System.currentTimeMillis())
                    if (dirtyBillMonths[requested] == revision) dirtyBillMonths.remove(requested)
                    billBusy = !hasBillCache(month)
                    saveBillArchive(owner, generation, requested, fresh)
                    savedDuringSync = true
                }
                for (requested in target) syncMonth(requested)
                if (!savedDuringSync && archiveWritePending && (force || billArchiveWarning == null)) {
                    saveBillArchive(owner, generation)
                }
                billBusy = false
                billSyncBusy = false
                foreground.complete(Unit)
                if (!billsComplete) {
                    val history = fetchBillPages(null)
                    ensureBillOwner(owner, generation)
                    billMonthTimes = billMonthTimes.filter { (m, at) -> billMonthCovered(m, currentMonth, at) }
                    val alreadySynced = billMonthTimes.keys.map(YearMonth::toString).toSet()
                    allBills = (history.filterNot { it.time.take(7) in alreadySynced } +
                        allBills.filter { it.time.take(7) in alreadySynced }).sortedByDescending { it.time }
                    billHistorySavedAt = System.currentTimeMillis()
                    billsComplete = true
                    saveBillArchive(owner, generation)
                } else {
                    for (missing in missingBillMonths(currentMonth, billHistorySavedAt, billMonthTimes)) syncMonth(missing)
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == billGeneration) {
                    val message = featureFailure(e, "账单同步失败，已有记录已保留")
                    if (!hasBillCache(month) || manualBillRefresh && billSyncBusy || e is LoginExpired) billError = message
                }
            }
            finally {
                if (generation == billGeneration) { fetchingBillMonth = null; billBusy = false; billSyncBusy = false }
                foreground.complete(Unit)
            }
        }
        return foreground
    }
    private suspend fun saveBillArchive(owner: String, generation: Int, month: YearMonth? = null, fresh: List<Bill> = emptyList()) {
        // A partially refetched month must never replace unreadable history.
        if (archiveNeedsRebuild && !billsComplete) return
        val fullSnapshot = archiveWritePending || archiveNeedsRebuild || month == null
        archiveWritePending = true
        val result = if (month != null && !fullSnapshot) {
            billArchive.writeMonth(owner, month, fresh, billMonthTimes.getValue(month))
        } else {
            billArchive.write(owner, BillArchive(allBills, billHistorySavedAt, billMonthTimes))
        }
        ensureBillOwner(owner, generation)
        billArchiveWarning = result.warning
        archiveWritePending = result != BillArchiveStore.WriteResult.SAVED
        if (!archiveWritePending) archiveNeedsRebuild = false
    }

    private suspend fun ensureBillOwner(owner: String, generation: Int) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (generation != billGeneration || session.paymentAccount != owner) throw CancellationException("Bill account changed")
    }
    private suspend fun fetchBillPages(month: YearMonth?): List<Bill> {
        val first = api.bills(1, month, "")
        val incoming = first.records.toMutableList()
        for (batch in (2..first.pages).chunked(3)) {
            val pages = coroutineScope { batch.map { page -> async { api.bills(page, month, "") } }.awaitAll() }
            pages.forEach { incoming.addAll(it.records) }
        }
        val fresh = incoming.distinctBy(BillLedger::key)
        if (first.total != null && fresh.size.toLong() != first.total) throw SchoolFailure("账单记录有更新，请下拉重新同步")
        return fresh
    }
    private fun resetBills() {
        billArchiveWarning = null
        archiveWritePending = false
        archiveNeedsRebuild = false
        billRestore?.cancel(); billRestore = null
        billJob?.cancel(); billGeneration++
        billForeground?.complete(Unit)
        billForeground = null
        allBills = emptyList(); billsComplete = false; billsOwner = ""; billHistorySavedAt = 0
        billMonthTimes = emptyMap(); dirtyBillMonths.clear(); syncingBillMonth = null
        fetchingBillMonth = null
        billBusy = false; billSyncBusy = false; billError = null
    }
    private fun readFavorites(): List<Dorm> = runCatching { JSONArray(session.electricFavorites).objects().mapNotNull(Dorm::parse) }.getOrDefault(emptyList())
    private fun saveFavorites() { session.electricFavorites = JSONArray().apply { favorites.forEach { put(it.toJson()) } }.toString() }
    fun rememberDorm() { val d = dorm ?: return; favorites = (listOf(d) + favorites.filter { it.fields() != d.fields() }).take(8); saveFavorites() }
    fun removeDorm(d: Dorm) { favorites = favorites.filter { it.fields() != d.fields() }; saveFavorites() }
    fun loadElectric() {
        if (electricLoaded) return
        queryElectric("电费服务暂时无法加载") {
            coroutineScope {
                val rules = async { api.electricRules() }
                val favorite = favorites.firstOrNull()
                val campuses = api.electricOptions(0, emptyMap()).options
                if (campuses.isEmpty()) throw SchoolFailure("学校暂未返回可选校区")
                electricOptions = listOf(campuses, emptyList(), emptyList(), emptyList())
                electricSelected = List(ElectricPolicy.keys.size) { null }
                electricResult = null
                electricRules = rules.await()
                electricLoaded = true
                if (favorite != null) {
                    selectSavedDorm(favorite)
                } else {
                    campuses.firstOrNull { it.name == "校本部" }?.let { selectElectric(0, it) }
                }
            }
        }
    }
    private suspend fun selectSavedDorm(d: Dorm) {
        val campus = electricOptions[0].firstOrNull { it.id == d.campus.id }
            ?: throw SchoolFailure("常用宿舍的校区已变更，请重新选择")
        electricSelected = listOf(campus, d.region, d.building, d.room)
        electricOptions = electricOptions.mapIndexed { i, options -> if (i == 0) options else emptyList() }
        electricResult = api.electricOptions(ElectricPolicy.keys.size, d.fields())
    }
    fun openElectricPicker(index: Int, open: () -> Unit) {
        if (electricBusy) return
        if (electricOptions[index].isNotEmpty()) {
            open()
        } else if (index > 0 && electricSelected[index - 1] != null) {
            queryElectric("宿舍选项暂时无法查询") {
                val options = api.electricOptions(index, electricFields(index)).options
                if (options.isEmpty()) throw SchoolFailure("学校暂未返回可选宿舍，请检查上一级选择")
                electricOptions = electricOptions.mapIndexed { i, choices -> if (i == index) options else choices }
                open()
            }
        }
    }
    fun useDorm(d: Dorm) {
        if (electricOptions[0].isEmpty()) return
        queryElectric("宿舍暂时无法查询") {
            electricResult = null
            selectSavedDorm(d)
        }
    }
    fun chooseElectric(index: Int, option: ElectricOption) {
        if (index !in electricOptions.indices || option !in electricOptions[index]) return
        queryElectric("宿舍暂时无法查询") { selectElectric(index, option) }
    }
    private fun queryElectric(fallback: String, query: suspend () -> Unit) {
        if (electricBusy) return
        electricBusy = true
        electricError = null
        electricJob = viewModelScope.launch {
            try { query() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { electricError = featureFailure(e, fallback) }
            finally { if (isActive) electricBusy = false }
        }
    }
    private suspend fun selectElectric(index: Int, option: ElectricOption) {
        electricSelected = electricSelected.take(index) + option + List(ElectricPolicy.keys.lastIndex - index) { null }
        electricOptions = electricOptions.mapIndexed { i, choices -> if (i > index) emptyList() else choices }
        electricResult = null
        val level = index + 1
        val result = api.electricOptions(level, electricFields(level))
        if (level == ElectricPolicy.keys.size) electricResult = result
        else electricOptions = electricOptions.mapIndexed { i, choices -> if (i == level) result.options else choices }
    }
    private fun electricFields(level: Int) =
        ElectricPolicy.keys.take(level).zip(electricSelected.take(level).map { requireNotNull(it).id }).toMap()

    fun refreshElectric() {
        if (electricBusy) return
        val index = electricSelected.indexOfLast { it != null }
        if (index >= 0) queryElectric("宿舍暂时无法查询") { selectElectric(index, requireNotNull(electricSelected[index])) }
        else { electricLoaded = false; loadElectric() }
    }
    private fun resetElectric() {
        electricJob?.cancel()
        electricLoaded = false
        electricBusy = false
        electricError = null
        electricRules = null
        electricOptions = List(ElectricPolicy.keys.size) { emptyList() }
        electricSelected = List(ElectricPolicy.keys.size) { null }
        electricResult = null
    }
    private fun featureFailure(e: Exception, fallback: String): String {
        if (e is LoginExpired) { needsLogin = true; return "请更新学校登录" }
        return if (e is SchoolFailure) e.message ?: fallback else fallback
    }
    fun logout() {
        viewModelScope.coroutineContext.cancelChildren()
        busy = false; rulesBusy = false; authenticatedToken = ""
        paymentJob?.cancel(); paymentNotice = null; pendingElectricEntry = null; paymentChecking = false; returnHomeAfterRecharge = false
        resetBills()
        viewModelScope.launch { billArchive.clear() }
        favorites = emptyList(); resetElectric()
        hideCode(); session.clear(keepPaidElectricity = true); hasSession = false; needsLogin = false; cards = emptyList(); methods = emptyList()
        config = null; rules = null; updatedAt = 0; error = null
    }
}
