package cn.mudlife.campuscard

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.pullrefresh.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterialApi::class)
@Composable private fun Refreshable(refreshing: Boolean, refresh: () -> Unit, content: @Composable () -> Unit) {
    val state = rememberPullRefreshState(refreshing, refresh)
    Box(Modifier.fillMaxSize().pullRefresh(state)) {
        content()
        PullRefreshIndicator(refreshing, state, Modifier.align(Alignment.TopCenter), backgroundColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.primary)
    }
}

@Composable internal fun ElectricPage(vm: CampusViewModel, showPending: () -> Unit, pay: (Dorm, String, Long) -> Unit) {
    var picker by remember { mutableIntStateOf(-1) }
    var quantity by rememberSaveable { mutableStateOf("") }
    var invalidQuantity by rememberSaveable { mutableStateOf(false) }
    val levels = listOf("校区", "区域", "楼栋", "房间")
    val result = vm.electricResult; val rules = vm.electricRules; val dorm = vm.dorm
    val price = result?.price ?: rules?.price.orEmpty()
    val fen = if (invalidQuantity) null else ElectricPolicy.cost(quantity, price)
    val minimum = maxOf(rules?.minFen ?: 1, result?.minFen ?: 1)
    val valid = !vm.electricBusy && vm.electricError == null && dorm != null && result != null && !result.blocked && rules != null && fen != null && fen in minimum..rules.maxFen && (result.fixedFen == null || result.fixedFen == fen)
    Refreshable(vm.electricBusy, vm::refreshElectric) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            vm.pendingElectricEntry?.let { entry ->
                Paper {
                    Text(entry.message, fontSize = 15.sp, lineHeight = 22.sp)
                    TextButton(onClick = showPending) { Text("查看原订单") }
                }
            }
            if (vm.favorites.isNotEmpty()) {
                Text("常用宿舍", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                vm.favorites.forEach { favorite ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { quantity = ""; invalidQuantity = false; vm.useDorm(favorite) }, enabled = !vm.electricBusy && vm.electricOptions[0].isNotEmpty(), modifier = Modifier.weight(1f)) { Text(favorite.title, maxLines = 2) }
                        IconButton(onClick = { vm.removeDorm(favorite) }) { Icon(Icons.Outlined.Close, "移除常用宿舍", Modifier.size(18.dp)) }
                    }
                }
            }
            Paper {
                levels.forEachIndexed { i, title ->
                    val canPick = !vm.electricBusy && (vm.electricOptions[i].isNotEmpty() || i > 0 && vm.electricSelected[i - 1] != null)
                    Row(Modifier.fillMaxWidth().clickable(enabled = canPick) { vm.openElectricPicker(i) { picker = i } }.padding(vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(52.dp))
                        Text(vm.electricSelected[i]?.name ?: "请选择", fontSize = 16.sp, modifier = Modifier.weight(1f).padding(end = 8.dp)); Icon(Icons.Outlined.ExpandMore, null, Modifier.size(19.dp))
                    }
                    if (i < levels.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            vm.electricError?.let { Text(it, fontSize = 14.sp); TextButton(onClick = vm::refreshElectric) { Text("重试") } }
            if (result != null && dorm != null) {
                Paper {
                    result.info.forEach { (key, value) -> Row(Modifier.padding(vertical = 7.dp)) { Text(key, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f)); Text(value, fontSize = 14.sp, modifier = Modifier.weight(1.5f)) } }
                    TextButton(onClick = vm::rememberDorm, enabled = vm.favorites.none { it.fields() == dorm.fields() }) { Icon(Icons.Outlined.BookmarkBorder, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(if (vm.favorites.any { it.fields() == dorm.fields() }) "已保存为常用" else "保存为常用宿舍") }
                }
                if (result.blocked) Text(result.message, fontSize = 14.sp)
                else Paper {
                    Text("购买电量", fontSize = 17.sp)
                    OutlinedTextField(
                        value = quantity,
                        onValueChange = {
                            // Don't turn a rejected decimal separator followed by a digit into a larger order.
                            val appendingAfterError = invalidQuantity && quantity.isNotEmpty() && it.startsWith(quantity)
                            invalidQuantity = appendingAfterError || (it.isNotEmpty() && !ElectricPolicy.validQuantity(it))
                            if (!invalidQuantity) quantity = it
                        },
                        label = { Text("电量（整度）") },
                        singleLine = true,
                        isError = invalidQuantity,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
                    )
                    if (invalidQuantity) Text("只支持正整数度数，请删除后重新输入", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    Row(Modifier.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) { Text("¥ $price / 度", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f)); Text(fen?.let { "¥ ${Money.yuan(it)}" } ?: "—", fontSize = 25.sp) }
                    if (fen != null && !valid && rules != null) Text("缴费范围 ¥${Money.yuan(minimum)}–${Money.yuan(rules.maxFen)}" + (result.fixedFen?.let { "，学校指定 ¥${Money.yuan(it)}" } ?: ""), fontSize = 12.sp)
                    Button(onClick = { if (fen != null) pay(dorm, quantity, fen) }, enabled = valid && vm.pendingElectricEntry == null, modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(12.dp)) { Text("下一步") }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
    if (picker >= 0) OptionPicker("选择${levels[picker]}", vm.electricOptions[picker], { picker = -1 }) { vm.chooseElectric(picker, it); picker = -1; quantity = ""; invalidQuantity = false }
}
@Composable internal fun ElectricRechargeReview(dorm: Dorm, quantity: String, fen: Long, notice: String, submit: () -> Unit) {
    var accepted by rememberSaveable(notice) { mutableStateOf(notice.isBlank()) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("确认电费充值", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("充值金额", fontSize = 13.sp, color = colors.onSurfaceVariant)
                        Text("¥ ${Money.yuan(fen)}", fontSize = 34.sp, fontWeight = FontWeight.SemiBold, color = colors.primary)
                    }
                    HorizontalDivider(color = colors.outlineVariant)
                    listOf("充值宿舍" to dorm.title, "购买电量" to "$quantity 度").forEach { (label, value) ->
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text(label, fontSize = 14.sp, color = colors.onSurfaceVariant)
                            Text(value, fontSize = 14.sp)
                        }
                    }
                }
            }
            if (notice.isNotBlank()) {
                Text("缴费须知", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(notice, fontSize = 14.sp, lineHeight = 22.sp, color = colors.onSurfaceVariant)
            }
        }
        if (notice.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = accepted, onCheckedChange = { accepted = it })
                Text("已阅读缴费须知", fontSize = 14.sp)
            }
        }
        Button(onClick = submit, enabled = accepted, modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(12.dp)) {
            Text("创建订单并前往微信")
        }
    }
}

@Composable private fun OptionPicker(title: String, options: List<ElectricOption>, dismiss: () -> Unit, select: (ElectricOption) -> Unit) {
    var search by remember { mutableStateOf("") }
    val matches = remember(options, search) { options.filter { it.name.contains(search, ignoreCase = true) } }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        Column {
            if (options.size > 10) OutlinedTextField(value = search, onValueChange = { search = it }, label = { Text("搜索") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp))
            LazyColumn(Modifier.heightIn(max = 330.dp)) {
                items(matches) { item ->
                    Text(item.name, fontSize = 16.sp, modifier = Modifier.fillMaxWidth()
                        .clickable { select(item) }.padding(vertical = 17.dp))
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text("取消") } })
}
