package cn.mudlife.app.timetable

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import cn.mudlife.app.MainActivity
import cn.mudlife.campuscard.SessionStore

class TimetableActivity : ComponentActivity() {
    companion object {
        const val EXTRA_ACCOUNT = "cn.mudlife.timetable.ACCOUNT"
        const val EXTRA_TERM = "cn.mudlife.timetable.TERM"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Forward before creating any standalone UI. MainActivity keeps its navigation and live sessions.
        if (intent.action == TodayTimetableWidget.OPEN_TODAY) {
            startActivity(Intent(this, MainActivity::class.java).setAction(TodayTimetableWidget.OPEN_TODAY)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
            return
        }
        val session = SessionStore(this)
        val owner = intent.getStringExtra(EXTRA_ACCOUNT).orEmpty().trim()
        if (owner.isEmpty() || owner != session.timetableOwner) {
            Toast.makeText(this, "请先选择已登录的校园账号", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        val dark = timetableThemeIsDark(this)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        setContent { StandaloneTimetable(this, owner, onExit = ::finish) }
    }
}
