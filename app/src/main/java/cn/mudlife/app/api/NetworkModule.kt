package cn.mudlife.app.api

import cn.mudlife.app.utils.PrefsHelper
import okhttp3.Interceptor
import okhttp3.RequestBody
import okio.BufferedSink
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

object NetworkModule {
    private var loginCode: String = ""
    private var userId: String = ""
    private var accountId: String = ""
    private var projectId: String = ""
    private var telephone: String = ""
    private var projectAccounts: Map<String, String> = emptyMap()

    @Synchronized
    fun setProjectAccounts(map: Map<String, String>) {
        projectAccounts = map.toMap()
    }

    @Synchronized
    fun saveProjectAccounts(expectedLogin: String, map: Map<String, String>): Boolean {
        if (expectedLogin != loginCode || !PrefsHelper.saveProjectAccounts(expectedLogin, map)) return false
        setProjectAccounts(map)
        return true
    }

    @Synchronized
    fun getAccountIdForProject(pid: String?): String? {
        if (pid.isNullOrBlank()) return accountId.ifEmpty { null }
        return projectAccounts[pid] ?: accountId.takeIf { pid == projectId && it.isNotEmpty() }
    }

    /** 从 SharedPreferences 恢复登录态 */
    @Synchronized
    fun restoreFromPrefs(): Boolean = synchronized(PrefsHelper) {
        updateAuth(PrefsHelper.loginCode, PrefsHelper.userId, PrefsHelper.accountId,
            PrefsHelper.projectId, PrefsHelper.telephone)
        setProjectAccounts(PrefsHelper.getProjectAccounts())
        loginCode.isNotEmpty()
    }

    @Synchronized
    fun updateAuth(
        loginCode: String,
        userId: String,
        accountId: String,
        projectId: String,
        telephone: String
    ) {
        if (this.userId != userId || this.telephone != telephone) setProjectAccounts(emptyMap())
        this.loginCode = loginCode
        this.userId = userId
        this.accountId = accountId
        this.projectId = projectId
        this.telephone = telephone
    }

    @Synchronized
    fun clearAuth() {
        loginCode = ""
        userId = ""
        accountId = ""
        projectId = ""
        telephone = ""
        projectAccounts = emptyMap()
    }

    @Synchronized
    fun authFields(overrideProjectId: String? = null): Map<String, String> {
        val pid = if (!overrideProjectId.isNullOrBlank() && overrideProjectId != "0" && overrideProjectId != "null") {
            overrideProjectId
        } else {
            projectId
        }
        val map = mutableMapOf(
            "loginCode" to loginCode,
            "userId" to userId,
            "projectId" to pid,
            "telephone" to telephone,
            "telPhone" to telephone,
            "phoneSystem" to "android",
            "version" to ServiceCompatibility.DEVICE
        )
        // 核心修复：精准匹配目标项目下的专属 accountId（如饮水机 3255 匹配 38184，洗浴 4253 匹配 5816）
        val targetAid = getAccountIdForProject(pid).orEmpty()
        if (targetAid.isNotEmpty()) {
            map["accountId"] = targetAid
        }
        return map
    }

    // Retrofit captures these query fields when the business call is created, before dispatch.
    @Synchronized
    internal fun queryAuth(requestProject: String? = null, requestAccount: String? = null): Map<String, String> {
        if (loginCode.isEmpty()) return emptyMap()
        return buildMap {
            put("loginCode", loginCode)
            put("userId", userId)
            put("telephone", telephone)
            put("phoneSystem", "android")
            put("version", ServiceCompatibility.DEVICE)
            if (requestProject == null && projectId.isNotEmpty()) put("projectId", projectId)
            if (requestAccount == null) {
                val matched = if (requestProject.isNullOrBlank() || requestProject == "0" || requestProject == "null")
                    accountId else getAccountIdForProject(requestProject)
                if (!matched.isNullOrEmpty()) put("accountId", matched)
            }
        }
    }

    private val singleSendInterceptor = Interceptor { chain ->
        val originalRequest = chain.request()
        if (originalRequest.body != null) {
            // OkHttp can follow a 503/Retry-After: 0 even when connection retries are disabled.
            chain.proceed(originalRequest.newBuilder()
                .method(originalRequest.method, SingleSendBody(originalRequest.body!!)).build())
        } else {
            chain.proceed(originalRequest)
        }
    }

    private val okHttpClient = OkHttpClient.Builder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .addInterceptor(singleSendInterceptor)
        .addInterceptor { chain ->
            val req = chain.request()
            var tryCount = 0
            var resp: okhttp3.Response? = null
            var lastException: Exception? = null
            val canRetry = (req.method == "GET" && !req.url.encodedPath.contains("verification") && !req.url.encodedPath.contains("verify"))
            val maxTries = if (canRetry) 2 else 1

            while (tryCount < maxTries) {
                try {
                    resp = chain.proceed(req)
                    break
                } catch (e: java.io.IOException) {
                    if (chain.call().isCanceled()) throw e
                    lastException = e
                    tryCount++
                    if (tryCount < maxTries && !chain.call().isCanceled()) {
                        try { Thread.sleep(350) } catch (_: InterruptedException) {}
                    }
                }
            }
            if (resp == null) {
                throw (lastException ?: java.io.IOException("Network request failed"))
            }
            resp
        }
        .build()

    val apiService: QzxyService = Retrofit.Builder()
        .baseUrl(QzxyService.BASE_URL)
        .client(okHttpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(QzxyService::class.java)
}

internal class SingleSendBody(private val body: RequestBody) : RequestBody() {
    override fun contentType() = body.contentType()
    override fun contentLength() = body.contentLength()
    override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
    override fun isOneShot() = true
}
