package cn.mudlife.app

import android.content.Intent
import android.os.Bundle
import android.util.AtomicFile
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import android.graphics.drawable.ColorDrawable
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.*
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cn.mudlife.app.api.NetworkModule
import cn.mudlife.app.timetable.TodayTimetableWidget
import cn.mudlife.app.ui.MainViewModel
import cn.mudlife.app.ui.UnifiedApp
import cn.mudlife.app.ui.theme.*
import cn.mudlife.app.utils.PrefsHelper
import cn.mudlife.app.utils.UpdateManager
import cn.mudlife.app.widget.DrinkingWaterWidget
import cn.mudlife.campuscard.CampusViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private var openTimetable by mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == TodayTimetableWidget.OPEN_TODAY) openTimetable = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openTimetable = savedInstanceState == null && intent.action == TodayTimetableWidget.OPEN_TODAY
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        lifecycleScope.launch(Dispatchers.IO) { UpdateManager.prepareUpdateCache(this@MainActivity) }
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                removeLegacyDiagnosticFiles()
                PrefsHelper.ensureInitialized(this@MainActivity, retryStorage = true)
                NetworkModule.restoreFromPrefs()
            }
            setContent {
                val appearance = remember { mutableStateOf(PrefsHelper.appearance(this@MainActivity)) }
                val life: MainViewModel = viewModel()
                val campus: CampusViewModel = viewModel()
                CircularRevealThemeHost(appearance, onAppearanceChanged = {
                    PrefsHelper.saveAppearance(it)
                    TodayTimetableWidget.refresh(this@MainActivity)
                    DrinkingWaterWidget.refresh(this@MainActivity)
                }) {
                    val windowDark = LocalThemeWindowDark.current
                    val background = AppColors.Background
                    SideEffect {
                        window.setBackgroundDrawable(ColorDrawable(background.toArgb()))
                        WindowCompat.getInsetsController(window, window.decorView).apply {
                            isAppearanceLightStatusBars = !windowDark
                            isAppearanceLightNavigationBars = !windowDark
                        }
                    }
                    UnifiedApp(life, campus, openTimetable) { openTimetable = false }
                }
            }
        }
    }

    private fun removeLegacyDiagnosticFiles() {
        File(filesDir, "mudlife_debug.log").delete()
        val directory = File(filesDir, "diagnostics")
        File(directory, "journal.log").delete()
        AtomicFile(File(directory, "pending-crash.log")).delete()
        directory.delete()
    }
}
