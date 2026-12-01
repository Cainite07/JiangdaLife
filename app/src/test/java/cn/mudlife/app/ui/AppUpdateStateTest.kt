package cn.mudlife.app.ui

import android.app.Application
import cn.mudlife.app.BuildConfig
import cn.mudlife.app.utils.UpdateInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [36])
class AppUpdateStateTest {
    @Test fun manualTapJoinsStartupCheckAndReopensKnownUpdate() = runBlocking {
        val pending = CompletableDeferred<Result<UpdateInfo>>()
        var calls = 0
        val state = AppUpdateState(this, { error(it) }) { calls++; pending.await() }
        state.checkUpdateOnStartup()
        state.checkUpdateOnStartup()
        state.checkUpdate(isManual = true)
        yield()
        assertEquals(1, calls)
        assertTrue(state.isCheckingUpdate)
        pending.complete(Result.success(UpdateInfo(versionCode = BuildConfig.VERSION_CODE + 1)))
        yield()
        assertTrue(state.showUpdateDialog)
        state.closeUpdateDialog()
        assertFalse(state.showUpdateDialog)
        state.checkUpdate(isManual = true)
        assertTrue(state.showUpdateDialog)
        assertEquals(1, calls)
    }

    @Test fun startupFailureIsSilentAndManualRetryReportsCurrentVersion() = runBlocking {
        var calls = 0
        val messages = mutableListOf<String>()
        val state = AppUpdateState(this, { messages.add(it) }) {
            if (++calls == 1) Result.failure(Exception("offline"))
            else Result.success(UpdateInfo(versionCode = BuildConfig.VERSION_CODE))
        }
        state.checkUpdateOnStartup()
        yield()
        assertTrue(messages.isEmpty())
        state.checkUpdate(isManual = true)
        yield()
        assertEquals(listOf("当前已是最新版本"), messages)
        assertFalse(state.isCheckingUpdate)
        assertFalse(state.showUpdateDialog)
    }
}
