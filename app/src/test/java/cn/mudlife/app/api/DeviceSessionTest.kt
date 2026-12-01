package cn.mudlife.app.api

import android.app.Application
import cn.mudlife.app.utils.PrefsHelper
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Retrofit
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [36])
class DeviceSessionTest {
    @Test fun onlyExplicitAuthenticationFailuresQualify() {
        assertTrue(DeviceSession.isExpired(401))
        assertTrue(DeviceSession.isExpired(false, 401, null))
        assertTrue(DeviceSession.isExpired(false, 0, "", "Token 过期"))
        assertTrue(DeviceSession.isExpired(false, 0, "账号已在其他设备登录"))
        for (status in listOf(403, 408, 429, 500, 503)) assertFalse(DeviceSession.isExpired(status))
        assertFalse(DeviceSession.isExpired(false, 307, "设备正在使用中"))
        assertFalse(DeviceSession.isExpired(false, 0, "登录服务暂不可用"))
        assertFalse(DeviceSession.isExpired(true, 0, "登录失效"))
    }

    @Test fun onlyAuthenticatedHttpOrBusinessFailureExpiresTheStoredSession() {
        val app = RuntimeEnvironment.getApplication()
        PrefsHelper.init(app)

        fun service(status: Int, body: String = ""): QzxyService = Retrofit.Builder()
            .baseUrl("https://example.invalid/")
            .callbackExecutor(Executor { it.run() })
            .client(OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(status).message("fixture").body(body.toResponseBody()).build()
            }.build()).build().create(QzxyService::class.java)

        for (response in listOf(service(401), service(200,
            """{"success":false,"errorCode":401,"data":["unexpected"]}"""))) {
            PrefsHelper.clearLifeAccount()
            PrefsHelper.loginCode = "fixture-token"
            PrefsHelper.userId = "fixture-user"
            NetworkModule.restoreFromPrefs()

            assertEquals(503, assertThrows(DeviceHttpException::class.java) {
                runBlocking { service(503).getUseCodeSafe() }
            }.status)
            assertEquals(401, assertThrows(DeviceHttpException::class.java) {
                runBlocking { service(401).loginSafe("fixture-phone", "fixture-password") }
            }.status)
            assertTrue(PrefsHelper.isLoggedIn)

            assertThrows(DeviceSessionExpired::class.java) { runBlocking { response.getUseCodeSafe() } }
            assertTrue(PrefsHelper.lifeSessionExpired)
            assertFalse(PrefsHelper.isLoggedIn)
        }
        PrefsHelper.clearLifeAccount()
    }

    @Test fun oldFailureCannotClearReplacementEvenWhenTokenIsReused() {
        val app = RuntimeEnvironment.getApplication()
        PrefsHelper.init(app)
        PrefsHelper.clearLifeAccount()
        PrefsHelper.loginCode = "fixture-token"
        PrefsHelper.userId = "fixture-user"
        val original = requireNotNull(PrefsHelper.lifeSession("fixture-token", "fixture-user"))
        assertNull(PrefsHelper.lifeSession("", "fixture-user"))
        assertNull(PrefsHelper.lifeSession("fixture-token", "another-user"))

        PrefsHelper.clearLifeAccount()
        PrefsHelper.loginCode = "fixture-token"
        PrefsHelper.userId = "fixture-user"
        assertFalse(PrefsHelper.expireLifeSession(original))
        assertTrue(PrefsHelper.isLoggedIn)
        assertFalse(PrefsHelper.lifeSessionExpired)

        val current = requireNotNull(PrefsHelper.lifeSession("fixture-token", "fixture-user"))
        assertTrue(PrefsHelper.expireLifeSession(current))
        PrefsHelper.init(app)
        assertFalse(PrefsHelper.isLoggedIn)
        assertTrue(PrefsHelper.lifeSessionExpired)
        PrefsHelper.clearLifeAccount()
    }
}
