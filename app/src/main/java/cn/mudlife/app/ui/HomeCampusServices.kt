package cn.mudlife.app.ui

import androidx.compose.ui.res.stringResource
import cn.mudlife.app.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.mudlife.app.ui.theme.AppColors
import cn.mudlife.app.utils.HapticHelper
import cn.mudlife.campuscard.CampusViewModel
import cn.mudlife.campuscard.Money
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val homeDateFormat = DateTimeFormatter.ofPattern("M月d日 · E", Locale.CHINA)

@Composable
internal fun HomePageHeader() {
    PageTitle(stringResource(R.string.app_name), padded = false) {
        Text(LocalDate.now().format(homeDateFormat), fontSize = 12.sp, color = AppColors.TextSecondary)
    }
}

@Composable
internal fun HomeCampusServices(
    campus: CampusViewModel,
    onPayment: () -> Unit,
    onRecharge: () -> Unit,
    onScan: () -> Unit,
    onElectric: () -> Unit,
    onCodes: () -> Unit
) {
    val dark = AppColors.isDark
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        HomeCampusBalance(campus, onPayment, onRecharge)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ServiceAction("付款码", Icons.Outlined.QrCode2, AppColors.Accent, Modifier.weight(1f), onPayment)
            ServiceAction("扫码出水", Icons.Outlined.QrCodeScanner, AppColors.Cold, Modifier.weight(1f), onScan)
            ServiceAction("宿舍电费", Icons.Outlined.Bolt, AppColors.Hot, Modifier.weight(1f), onElectric)
            ServiceAction("使用码", Icons.Outlined.Key, if (dark) Color(0xFFB2A4BB) else Color(0xFF73667C),
                Modifier.weight(1f), onCodes)
        }
    }
}

@Composable
private fun ServiceAction(title: String, icon: ImageVector, tint: Color, modifier: Modifier, action: () -> Unit) {
    val context = LocalContext.current
    Column(
        modifier.clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button) { HapticHelper.tick(context); action() }
            .heightIn(min = 77.dp).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier.size(46.dp).background(tint.copy(alpha = if (AppColors.isDark) .21f else .17f), RoundedCornerShape(15.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, Modifier.size(24.dp), tint = tint)
        }
        Spacer(Modifier.height(8.dp))
        Text(title, color = AppColors.TextPrimary, fontSize = 14.sp, lineHeight = 18.sp,
            fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    }
}

@Composable
private fun HomeCampusBalance(campus: CampusViewModel, onClick: () -> Unit, recharge: () -> Unit) {
    val context = LocalContext.current
    Surface(
        onClick = { HapticHelper.tick(context); onClick() },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.Transparent
    ) {
        CampusBalanceFace(campus) { ink ->
            val action = when {
                campus.needsLogin -> "重新登录"
                !campus.hasSession -> "去登录"
                campus.currentCard?.blocked == true -> "暂不可充值"
                campus.currentCard == null -> if (campus.busy) "读取中" else "重试"
                else -> "充值"
            }
            Surface(
                onClick = {
                    HapticHelper.tick(context)
                    when {
                        !campus.hasSession || campus.needsLogin -> onClick()
                        campus.currentCard == null -> campus.refresh()
                        else -> recharge()
                    }
                },
                enabled = campus.needsLogin || !campus.hasSession ||
                    (campus.currentCard?.blocked == false || campus.currentCard == null && !campus.busy),
                color = Color.Black.copy(alpha = .14f), shape = RoundedCornerShape(50)
            ) {
                Text(action, Modifier.padding(horizontal = 18.dp, vertical = 7.dp),
                    color = ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun CampusBalanceFace(vm: CampusViewModel, trailing: @Composable (Color) -> Unit) {
    val signedIn = vm.hasSession && !vm.needsLogin
    val balance = if (signedIn) vm.currentCard?.balance(vm.config?.accountType.orEmpty()) else null
    val base = if (AppColors.isDark) AppColors.ActiveBg else AppColors.Accent
    val ink = if (AppColors.isDark) AppColors.TextPrimary else AppColors.OnAccent
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).drawWithCache {
        val wash = Brush.horizontalGradient(listOf(base, lerp(base, ink, .09f)))
        val w = size.width
        val h = size.height
        val waves = Path().apply {
            repeat(7) { i ->
                val y = h * (.51f + i * .078f)
                moveTo(w * .36f, h * 1.09f)
                cubicTo(w * .65f, h * 1.05f, w * .68f, y - h * .42f, w * 1.05f, y + h * .22f)
            }
        }
        val stroke = Stroke(.85.dp.toPx())
        onDrawBehind {
            drawRect(wash)
            drawPath(waves, ink.copy(alpha = .14f), style = stroke)
        }
    }.padding(horizontal = 20.dp, vertical = 16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.CreditCard, null, Modifier.size(18.dp), tint = ink)
            Spacer(Modifier.width(7.dp))
            Text(if (balance != null && vm.error != null) "校园卡余额 · 上次同步" else "校园卡余额",
                Modifier.weight(1f), color = ink, fontSize = 13.sp)
            trailing(ink)
        }
        Spacer(Modifier.height(8.dp))
        if (balance != null) CampusAmount(balance, ink)
        else Text(when {
            vm.needsLogin -> "学校登录已过期"
            !vm.hasSession -> "未登录学校账号"
            vm.busy -> "正在获取余额"
            else -> "暂未获取余额"
        }, color = ink, fontSize = 18.sp, lineHeight = 32.sp)
    }
}

@Composable
private fun CampusAmount(fen: Long, ink: Color) {
    val size = 36
    Text(buildAnnotatedString {
        withStyle(SpanStyle(fontSize = (size * .62f).sp)) { append("¥ ") }
        append(Money.yuan(fen))
    }, color = ink, fontSize = size.sp, lineHeight = (size + 6).sp,
        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium)
}
