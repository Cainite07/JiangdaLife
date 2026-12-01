package cn.mudlife.app.model

private val explicitExpiryMessages = listOf(
    "被挤下线", "账号已在其他设备", "在其他设备登录", "在另一台设备登录",
    "token失效", "token过期", "token已失效", "token已过期",
    "登录已失效", "登录已过期", "登录失效", "登录过期", "登录状态已失效", "登录状态已过期"
)

internal fun isExplicitSessionExpiry(message: String?): Boolean {
    val text = message.orEmpty().filterNot(Char::isWhitespace).lowercase()
    return explicitExpiryMessages.any(text::contains)
}
