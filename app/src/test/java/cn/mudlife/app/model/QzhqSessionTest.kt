package cn.mudlife.app.model

import cn.mudlife.app.api.QzhqNetwork
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QzhqSessionTest {
    @Test fun explicitExpiryInvalidatesOnlyTheRequestingSession() {
        for (code in listOf(8, 401)) {
            val response = QzhqResponse<Unit>(code, "登录失效")
            assertTrue(response.expiresSession("current", "current"))
            assertFalse(response.expiresSession("old", "replacement"))
            assertFalse(response.expiresSession("", ""))
        }
    }

    @Test fun explicitFailureMessageCanIdentifyExpiryWithoutTheUsualCode() {
        assertTrue(QzhqResponse<Unit>(-1, "登录状态已失效，请重新登录").expiresSession("current", "current"))
        assertFalse(QzhqResponse<Unit>(-1, "登录状态已失效，请重新登录").expiresSession("old", "new"))
        assertFalse(QzhqResponse<Unit>(-1, "登录服务暂不可用").expiresSession("current", "current"))
        assertFalse(QzhqResponse<Unit>(0, "登录失效").expiresSession("current", "current"))
    }

    @Test fun malformedFailurePayloadDoesNotHideAnExplicitExpiry() = runBlocking {
        val malformedData = QzhqNetwork.parseResponse(
            """{"errorCode":8,"message":"登录失效","data":["unexpected"]}""", QzhqUseCodeData::class.java
        )
        assertTrue(malformedData.isSessionExpired)

        val messageOnly = QzhqNetwork.parseResponse(
            """{"message":"登录状态已失效，请重新登录"}""", QzhqUseCodeData::class.java
        )
        assertTrue(messageOnly.isSessionExpired)
    }

    @Test fun NetworkAndOtherServiceFailuresDoNotLogOutAnAccount() {
        for (code in listOf(0, -1, 403, 500)) {
            assertFalse(QzhqResponse<Unit>(code).expiresSession("current", "current"))
        }
    }
}
