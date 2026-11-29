package cn.mudlife.campuscard

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.mudlife.app.model.billMonthIsFresh
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
    var paymentChecking by mutableStateOf(false); private set
    private var paymentJob: Job? = null
    private var lastPaymentCheck = 0L
    var billRecords by mutableStateOf(emptyList<Bill>()); private set
    val billTypes = BillPolicy.filters
    var billBusy by mutableStateOf(false); private set
    var billError by mutableStateOf<String?>(null); private set
    var billMonth by mutableStateOf(BillPeriodPolicy.restore(session.billPeriod)); private set
    var billType by mutableStateOf(""); private set
    var billIncome by mutableStateOf<Long?>(null); private set
    var billExpenses by mutableStateOf<Long?>(null); private set
    var billHasMore by mutableStateOf(false); private set
    var billSummaryBusy by mutableStateOf(false); private set
    var billSummaryError by mutableStateOf<String?>(null); private set
    var billTotal by mutableStateOf<Long?>(null); private set
    var billSyncBusy by mutableStateOf(false); private set
    var billRefreshRevision by mutableIntStateOf(0); private set
    var billMonths by mutableStateOf(listOf(YearMonth.now())); private set
    private val billArchive = BillArchiveStore(app)
    var allBills by mutableStateOf(emptyList<Bill>()); private set
    var billsComplete by mutableStateOf(false); private set
    private var billsOwner = ""
    private var billHistorySavedAt = 0L
    private var billMonthTimes by mutableStateOf(emptyMap<YearMonth, Long>())
    private val dirtyBillMonths = mutableMapOf<YearMonth, Int>()
    private var billCacheRestored = false
    private var syncingBillMonth: YearMonth? = null
    private var fetchingBillMonth: YearMonth? = null
    private var manualBillRefresh = false
    private var billLimit = 30
    private var billJob: Job? = null
    private var billForeground: CompletableDeferred<Unit>? = null
    private var billSummaryJob: Job? = null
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

    init { if (hasSession) refresh() }

    fun refresh() {
        if (busy || !session.hasSession) return
        val requestToken = authenticatedToken
        busy = true
        viewModelScope.launch {
            try {
                val freshConfig = api.config()
                val freshCards = api.cards()
                val previousAccount = selected
                val card = freshCards.find { it.account == selected } ?: freshCards.firstOrNull()
                val account = card?.account.orEmpty()
                if (!session.selectAccount(requestToken, account, card)) return@launch
                config = freshConfig; cards = freshCards; selected = account
                if (previousAccount != selected) { resetBills(); billMonth = BillPeriodPolicy.restore(session.billPeriod); resetElectric() }
                favorites = readFavorites()
                hasSession = true; needsLogin = false; error = null; updatedAt = System.currentTimeMillis()
            } catch (_: LoginExpired) {
                needsLogin = true; error = "学校会话需要更新，本机登录记录已保留"; hideCode()
            } catch (e: IOException) {
                error = e.takeIf { it is SchoolFailure }?.message ?: "暂时连接不上学校服务，请检查网络后重试。登录已保留。"
            } catch (_: Exception) { error = "学校数据暂时无法识别，登录已保留，请稍后重试" }
            finally { busy = false }
        }
    }
    fun authenticated() {
        if (authenticatedToken != session.token) {
            viewModelScope.coroutineContext.cancelChildren()
            resetBills(); hideCode()
            cards = emptyList(); config = null; methods = emptyList(); rules = null; rulesBusy = false
            resetElectric()
            busy = false; authenticatedToken = session.token
        }
        hasSession = session.hasSession; needsLogin = false; refresh()
    }
    fun selectCard(account: String) {
        if (!session.selectAccount(authenticatedToken, account, cards.find { it.account == account })) return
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
        if (hasSession && System.currentTimeMillis() - updatedAt > 60000) refresh()
        checkPendingPayment()
    }
    fun checkPendingPayment() {
        if (!foreground || !hasSession || paymentJob?.isActive == true || SystemClock.elapsedRealtime() - lastPaymentCheck < 5000) return
        val payment = PendingPayment.capture(session) ?: return
        lastPaymentCheck = SystemClock.elapsedRealtime(); paymentChecking = true
        paymentJob = viewModelScope.launch {
            try {
                var state = PaymentState.UNKNOWN
                for (wait in listOf(0L, 1500L, 3000L, 5000L)) {
                    delay(wait)
                    if (!foreground || !payment.matches(session)) return@launch
                    state = api.pendingPaymentStatus(payment)
                    if (state != PaymentState.AWAITING) break
                }
                if (!payment.matches(session) || !foreground) return@launch
                paymentNotice = PaymentPolicy.message(state)
                if (state == PaymentState.PAID) { session.clearPending(); confirmedPayment(payment.kind) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { paymentNotice = featureFailure(e, "暂时无法核对支付，原订单已保留") }
            finally { paymentChecking = false }
        }
    }
    fun confirmedPayment(kind: String) {
        paymentNotice = PaymentPolicy.message(PaymentState.PAID)
        val owner = session.paymentAccount
        if (owner.isNotBlank()) {
            if (owner != billsOwner) { resetBills(); billsOwner = owner }
            billRefreshRevision++
            dirtyBillMonths[YearMonth.now()] = billRefreshRevision
        }
        refresh()
        if (kind == "electric" && dorm != null) refreshElectric()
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
            } catch (_: LoginExpired) { needsLogin = true; codeError = "学校会话需要更新" }
            catch (e: IOException) { codeError = e.takeIf { it is SchoolFailure }?.message ?: "付款码加载失败，请检查网络后重试" }
            finally { if (generation == codeGeneration) { codeBusy = false; code = null; codeSeconds = 0 } }
        }
    }
    fun loadRechargeRules() {
        if (rulesBusy) return
        val fee = config?.feeItem?.takeIf { it.isNotBlank() } ?: return
        rulesBusy = true; rulesError = null; rules = null
        viewModelScope.launch {
            try { rules = api.rechargeRules(fee) }
            catch (_: LoginExpired) { needsLogin = true; rulesError = "请先更新学校登录" }
            catch (e: IOException) { rulesError = e.takeIf { it is SchoolFailure }?.message ?: "充值规则暂时无法获取，请稍后重试" }
            finally { rulesBusy = false }
        }
    }
    fun updateStartupCode(value: Boolean) { startupCode = value; session.startupCode = value }
    fun updateBrightCode(value: Boolean) { brightCode = value; session.brightCode = value }
    fun changeBillMonth(month: YearMonth?) {
        session.billPeriod = BillPeriodPolicy.save(month)
        if (month == billMonth) return
        billMonth = month; billLimit = 30; rebuildBills(); if (!billsComplete) loadBillSummary()
    }
    fun changeBillType(type: String) {
        if (type == billType || type !in billTypes.map { it.id }) return
        billType = type; billLimit = 30; rebuildBills()
    }
    fun enterBills(month: YearMonth?) = syncBills(month, false)
    fun refreshBills(month: YearMonth?) = syncBills(month, true)
    fun refreshBills() { syncBills(billMonth, true) }
    fun billMonthComplete(month: YearMonth?) = billsComplete || (month != null && month in billMonthTimes)
    fun hasBillCache(month: YearMonth?) = billMonthComplete(month) || (month == null && billMonthTimes.isNotEmpty())

    fun loadBills(reset: Boolean = false, force: Boolean = false) {
        if (reset || force || billError != null) syncBills(billMonth, force = true)
        else { billLimit += 30; rebuildBills() }
    }
    private fun rebuildBills() {
        val rows = BillLedger.select(allBills, billMonth, billType)
        billRecords = rows.take(billLimit); billHasMore = rows.size > billLimit
        billMonths = BillLedger.months(allBills)
        billTotal = if (billsComplete) rows.size.toLong() else null
        if (billsComplete) {
            billSummaryJob?.cancel(); billSummaryBusy = false; billSummaryError = null
            val summary = BillLedger.summary(allBills, billMonth)
            billIncome = summary.income; billExpenses = summary.expenses
        }
    }
    private fun loadBillSummary() {
        billSummaryJob?.cancel()
        val month = billMonth; val generation = billGeneration
        billIncome = null; billExpenses = null; billSummaryBusy = true; billSummaryError = null
        billSummaryJob = viewModelScope.launch {
            try {
                val result = api.billSummary(month)
                if (generation == billGeneration && month == billMonth && !billsComplete) { billIncome = result.income; billExpenses = result.expenses }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { if (generation == billGeneration && month == billMonth) billSummaryError = featureFailure(e, "统计暂时无法加载") }
            finally { if (generation == billGeneration && month == billMonth) billSummaryBusy = false }
        }
    }
    private fun syncBills(month: YearMonth?, force: Boolean): Job? {
        val owner = session.paymentAccount
        if (!hasSession || owner.isBlank() || needsLogin) return null
        if (owner != billsOwner) { resetBills(); billsOwner = owner }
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
                if (!billCacheRestored) {
                    val stored = billArchive.read(owner)
                    ensureBillOwner(owner, generation)
                    billCacheRestored = true
                    if (stored != null) {
                        allBills = stored.records
                        billHistorySavedAt = stored.savedAt
                        billsComplete = stored.savedAt > 0
                        billMonthTimes = stored.months
                        billBusy = !hasBillCache(month)
                        rebuildBills()
                    }
                }
                for (requested in target) {
                    val revision = dirtyBillMonths[requested]
                    val savedAt = billMonthTimes[requested] ?: billHistorySavedAt
                    if (!force && revision == null && billMonthIsFresh(requested, currentMonth, savedAt, System.currentTimeMillis())) continue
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
                    rebuildBills()
                    billArchive.write(owner, BillArchive(allBills, billHistorySavedAt, billMonthTimes))
                    ensureBillOwner(owner, generation)
                }
                billBusy = false
                billSyncBusy = false
                foreground.complete(Unit)
                if (!billsComplete) {
                    val history = fetchBillPages(null)
                    ensureBillOwner(owner, generation)
                    val alreadySynced = billMonthTimes.keys.map(YearMonth::toString).toSet()
                    allBills = (history.filterNot { it.time.take(7) in alreadySynced } + allBills).sortedByDescending { it.time }
                    billHistorySavedAt = System.currentTimeMillis()
                    billsComplete = true
                    rebuildBills()
                    billArchive.write(owner, BillArchive(allBills, billHistorySavedAt, billMonthTimes))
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
        billJob?.cancel(); billSummaryJob?.cancel(); billGeneration++
        billForeground?.complete(Unit)
        billForeground = null
        allBills = emptyList(); billsComplete = false; billsOwner = ""; billHistorySavedAt = 0
        billMonthTimes = emptyMap(); dirtyBillMonths.clear(); billCacheRestored = false; syncingBillMonth = null; billLimit = 30
        fetchingBillMonth = null
        billRecords = emptyList(); billTotal = null; billIncome = null; billExpenses = null
        billBusy = false; billSyncBusy = false; billSummaryBusy = false; billError = null; billSummaryError = null; billMonths = listOf(YearMonth.now())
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
        paymentJob?.cancel(); paymentNotice = null; paymentChecking = false
        resetBills()
        viewModelScope.launch { billArchive.clear() }
        favorites = emptyList(); resetElectric()
        hideCode(); session.clear(); hasSession = false; needsLogin = false; cards = emptyList(); methods = emptyList()
        config = null; rules = null; updatedAt = 0; error = null
    }
}
