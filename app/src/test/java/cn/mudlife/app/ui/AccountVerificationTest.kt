package cn.mudlife.app.ui

import cn.mudlife.app.utils.AccountRequests
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AccountVerificationTest {
    @Test fun retryAfterOfflineAndExpiryTakesPriority() = runBlocking {
        var status = AccountVerification.IDLE
        val labels = mutableListOf<String>()
        fun record(next: AccountVerification) {
            status = next
            labels += accountVerificationLabel(true, false, next)
        }
        verifyAccount(::record) { throw IOException("offline") }
        assertEquals(listOf("正在验证", "暂无法验证"), labels)
        assertEquals("已过期 · 重新登录", accountVerificationLabel(true, true, status))
        verifyAccount(::record) { true }
        assertEquals(listOf("正在验证", "暂无法验证", "正在验证", "已登录"), labels)
    }

    @Test fun oldAccountFailureCannotReplaceNewAccountVerification() = runBlocking {
        var owner = listOf("old")
        val requests = AccountRequests(this) { owner }
        var status = AccountVerification.IDLE
        val response = CompletableDeferred<Boolean>()
        val old = requests.launch { verifyAccount({ status = it }) { request { response.await() } } }
        yield()
        assertEquals(AccountVerification.CHECKING, status)
        owner = listOf("new")
        requests.launch { verifyAccount({ status = it }) { request { true } } }.join()
        response.completeExceptionally(IOException("old offline"))
        old.join()
        assertEquals(AccountVerification.IDLE, status)
    }
}
