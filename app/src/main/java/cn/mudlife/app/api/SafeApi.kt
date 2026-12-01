package cn.mudlife.app.api

import cn.mudlife.app.utils.PrefsHelper
import com.google.gson.Gson
import com.google.gson.JsonParser
import cn.mudlife.app.model.BaseResponse
import cn.mudlife.app.model.BillDetail
import cn.mudlife.app.model.BillItem
import cn.mudlife.app.model.CloseOrderResult
import cn.mudlife.app.model.DownRateResult
import cn.mudlife.app.model.DeviceInfo
import cn.mudlife.app.model.LoginData
import cn.mudlife.app.model.OrderStatus
import cn.mudlife.app.model.UseCodeData
import cn.mudlife.app.model.WalletData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.FormBody
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class DeviceHttpException(val status: Int) : java.io.IOException("HTTP $status")

private val gson = Gson()

private data class DevicePayload(val json: String, val session: PrefsHelper.LifeSession?)

private suspend fun Call<ResponseBody>.awaitString(): DevicePayload {
    val request = request()
    val form = request.body as? FormBody
    fun authField(name: String): String? = request.url.queryParameter(name)
        ?: form?.let { body -> (0 until body.size).firstOrNull { body.name(it) == name }?.let(body::value) }
    val token = authField("loginCode")
    val session = PrefsHelper.lifeSession(token, authField("userId"))
    if (!token.isNullOrBlank() && session == null) throw CancellationException("Device account changed")
    val json = try { awaitBody() } catch (error: Exception) {
        if (error is DeviceHttpException && DeviceSession.isExpired(error.status) && session != null) {
            DeviceSession.expire(session)
            throw DeviceSessionExpired()
        }
        ensureCurrentSession(session)
        throw error
    }
    return DevicePayload(json, session)
}

private suspend fun Call<ResponseBody>.awaitBody(): String {
    return suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { this.cancel() }
        this.enqueue(object : Callback<ResponseBody> {
            override fun onResponse(call: Call<ResponseBody>, response: Response<ResponseBody>) {
                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null) {
                        try {
                            cont.resume(body.string())
                        } catch (e: java.io.IOException) {
                            cont.resumeWithException(e)
                        }
                    } else {
                        cont.resumeWithException(Exception("Empty response body"))
                    }
                } else {
                    response.errorBody()?.close()
                    cont.resumeWithException(DeviceHttpException(response.code()))
                }
            }

            override fun onFailure(call: Call<ResponseBody>, t: Throwable) {
                cont.resumeWithException(t)
            }
        })
    }
}

private suspend fun <T> parse(payload: DevicePayload, dataClass: Class<T>): BaseResponse<T> = withContext<BaseResponse<T>>(Dispatchers.Default) {
        try {
        val obj = JsonParser.parseString(payload.json).asJsonObject
        val success = obj.get("success")?.let { if (it.isJsonNull) false else it.asBoolean } ?: false
        val errorCode = obj.get("errorCode")?.let { if (it.isJsonNull) 0 else it.asInt } ?: 0
        val errorMessage = obj.get("errorMessage")?.let { if (it.isJsonNull) null else it.asString }
        val msg = obj.get("msg")?.let { if (it.isJsonNull) null else it.asString }
        val dataElement = obj.get("data")
        val data: T? = if (!DeviceSession.isExpired(success, errorCode, errorMessage, msg) && dataElement != null && !dataElement.isJsonNull) {
            gson.fromJson(dataElement, dataClass)
        } else null
        BaseResponse(success, data, errorCode, errorMessage, msg)
    } catch (e: Exception) {
        BaseResponse(false, null, -1, "服务响应格式异常", null)
    }
}.checkSession(payload.session)

private suspend fun <T> parseList(payload: DevicePayload, elementClass: Class<T>): BaseResponse<List<T>> = withContext<BaseResponse<List<T>>>(Dispatchers.Default) {
        try {
        val obj = JsonParser.parseString(payload.json).asJsonObject
        val success = obj.get("success")?.let { if (it.isJsonNull) false else it.asBoolean } ?: false
        val errorCode = obj.get("errorCode")?.let { if (it.isJsonNull) 0 else it.asInt } ?: 0
        val errorMessage = obj.get("errorMessage")?.let { if (it.isJsonNull) null else it.asString }
        val msg = obj.get("msg")?.let { if (it.isJsonNull) null else it.asString }
        val dataElement = obj.get("data")
        val data: List<T>? = if (!DeviceSession.isExpired(success, errorCode, errorMessage, msg) && dataElement != null && dataElement.isJsonArray) {
            val result = mutableListOf<T>()
            for (item in dataElement.asJsonArray) {
                result.add(gson.fromJson(item, elementClass))
            }
            result
        } else null
        BaseResponse(success, data, errorCode, errorMessage, msg)
    } catch (e: Exception) {
        BaseResponse(false, null, -1, "服务响应格式异常", null)
    }
}.checkSession(payload.session)

private suspend fun <T> BaseResponse<T>.checkSession(session: PrefsHelper.LifeSession?): BaseResponse<T> {
    if (session != null && DeviceSession.isExpired(success, errorCode, errorMessage, msg)) {
        DeviceSession.expire(session)
        throw DeviceSessionExpired()
    }
    ensureCurrentSession(session)
    return this
}

private fun ensureCurrentSession(session: PrefsHelper.LifeSession?) {
    if (session != null && session != PrefsHelper.lifeSession(session.token, session.user)) {
        throw CancellationException("Device account changed")
    }
}

suspend fun QzxyService.loginSafe(
    telephone: String,
    password: String,
    phoneSystem: String = "android",
    type: Int = 0,
    version: String = ServiceCompatibility.DEVICE
): BaseResponse<LoginData> = parse(login(telephone, password, phoneSystem, type, version).awaitString(), LoginData::class.java)

suspend fun QzxyService.getWalletSafe(): BaseResponse<WalletData> =
    parse(getWallet().awaitString(), WalletData::class.java)

suspend fun QzxyService.getDeviceInfoSafe(mac: String): BaseResponse<DeviceInfo> =
    parse(getDeviceInfo(mac).awaitString(), DeviceInfo::class.java)

suspend fun QzxyService.downRateSafe(
    xfModel: Int = 0,
    snCode: String,
    auth: Map<String, String>
): BaseResponse<DownRateResult> = parse(downRate(xfModel, snCode, auth).awaitString(), DownRateResult::class.java)

suspend fun QzxyService.closeOrderSafe(
    snCode: String,
    orderNo: String,
    auth: Map<String, String>
): BaseResponse<Unit> = parse(closeOrder(snCode, orderNo, auth).awaitString(), Unit::class.java)

suspend fun QzxyService.downRateResultSafe(
    snCode: String,
    auth: Map<String, String>
): BaseResponse<DownRateResult> = parse(downRateResult(snCode, auth).awaitString(), DownRateResult::class.java)

suspend fun QzxyService.closeOrderResultSafe(
    snCode: String,
    orderNo: String,
    auth: Map<String, String>
): BaseResponse<CloseOrderResult> = parse(closeOrderResult(snCode, orderNo, auth).awaitString(), CloseOrderResult::class.java)

suspend fun QzxyService.consumeOrderResultSafe(
    snCode: String,
    orderNo: String,
    auth: Map<String, String>
): BaseResponse<CloseOrderResult> = parse(consumeOrderResult(snCode, orderNo, auth).awaitString(), CloseOrderResult::class.java)

suspend fun QzxyService.queryUsingSafe(
    xfModel: Int = 0,
    snCode: String,
    auth: Map<String, String>
): BaseResponse<OrderStatus> = parse(queryUsing(xfModel, snCode, auth).awaitString(), OrderStatus::class.java)

data class UserProjectItem(
    val userId: Long = 0,
    val projectId: Long = 0,
    val accountId: Long = 0
)

suspend fun QzxyService.getUserProjectsSafe(): BaseResponse<List<UserProjectItem>> =
    parseList(getUserProjects().awaitString(), UserProjectItem::class.java)

suspend fun QzxyService.getBillListSafe(
    month: String,
    billRequestType: Int = 0,
    projectId: String? = null,
    accountId: String? = null
): BaseResponse<List<BillItem>> = parseList(getBillList(month, billRequestType, projectId, accountId).awaitString(), BillItem::class.java)

suspend fun QzxyService.getBillDetailSafe(
    orderId: String,
    consumeDate: String
): BaseResponse<BillDetail> = parse(getBillDetail(orderId, consumeDate).awaitString(), BillDetail::class.java)

suspend fun QzxyService.updateUseCodeStatusSafe(
    status: Int,
    auth: Map<String, String>
): BaseResponse<Unit> = parse(updateUseCodeStatus(status, auth).awaitString(), Unit::class.java)

suspend fun QzxyService.getUseCodeSafe(): BaseResponse<UseCodeData> =
    parse(getUseCode().awaitString(), UseCodeData::class.java)

suspend fun QzxyService.setUseCodeSafe(
    useCode: String,
    auth: Map<String, String>
): BaseResponse<UseCodeData> = parse(setUseCode(useCode, auth).awaitString(), UseCodeData::class.java)

suspend fun QzxyService.generateUseCodeSafe(
    auth: Map<String, String>
): BaseResponse<UseCodeData> = parse(generateUseCode(auth).awaitString(), UseCodeData::class.java)

suspend fun QzxyService.getVerificationCodeSafe(telephone: String): BaseResponse<Unit> {
    val secret = cn.mudlife.app.utils.SignUtils.sign(telephone)
    return parse(this.getVerificationCode(telephone, secret = secret).awaitString(), Unit::class.java)
}

suspend fun QzxyService.registerAndLoginSafe(telephone: String, smsCode: String): BaseResponse<LoginData> =
    parse(registerAndLogin(telephone, smsCode).awaitString(), LoginData::class.java)
