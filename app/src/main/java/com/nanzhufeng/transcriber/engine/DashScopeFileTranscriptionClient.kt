package com.nanzhufeng.transcriber.engine

import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import okhttp3.ConnectionPool
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.util.concurrent.TimeUnit
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resumeWithException

enum class FileTranscriptionModel(val modelId: String, val displayName: String) {
    QWEN_AUDIO_31("qwen-audio-3.1-asr-flash-filetrans", "高精度 Qwen"),
    PARAFORMER_V2("paraformer-v2", "低成本 Paraformer"),
}

data class FileTranscriptionUsage(
    val durationMillis: Long?,
    val inputTokens: Long?,
    val outputTokens: Long?,
)

sealed interface FileTranscriptionState {
    data class Waiting(val status: String) : FileTranscriptionState
    data class Ready(val resultUrl: String, val usage: FileTranscriptionUsage) : FileTranscriptionState
    data class Failed(val message: String, val safeTechnicalDetail: String? = null) : FileTranscriptionState
}

/** Private temporary audio upload and file ASR transport. Callers persist submitted task IDs before
 * polling. Only the upload exchange retries automatically. */
class DashScopeFileTranscriptionClient(
    private val readApiKey: () -> String?,
    client: OkHttpClient,
    private val baseUrl: HttpUrl,
) {
    init {
        require((baseUrl.isHttps && (baseUrl.host == "dashscope.aliyuncs.com" ||
            baseUrl.host.endsWith(".maas.aliyuncs.com"))) ||
            (baseUrl.host == "localhost" || baseUrl.host == "127.0.0.1")) {
            "文件转写服务必须使用百炼官方 HTTPS 端点"
        }
        require(baseUrl.encodedPath.endsWith('/')) { "文件转写服务地址必须以斜杠结束" }
    }
    private val apiClient = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()
    private val resultClient = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS).callTimeout(180, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).build()

    suspend fun uploadAudio(model: FileTranscriptionModel, wav: ByteArray): String {
        // Uploads do not create ASR tasks. A fresh object prevents forbid-overwrite failures
        // when an earlier POST completed but its response was lost. Never retry submit here.
        repeat(2) { attempt ->
            try { return uploadAudioOnce(model, wav) } catch (error: EngineTranscriptionException) {
                val status = error.errorCode.substringAfter("_HTTP_", "").toIntOrNull()
                val transient = error.errorCode in setOf(
                    "FILETRANS_UPLOAD_TIMEOUT", "FILETRANS_UPLOAD_NETWORK",
                    "FILETRANS_UPLOAD_POLICY_TIMEOUT", "FILETRANS_UPLOAD_POLICY_NETWORK",
                ) ||
                    status in setOf(408, 429, 500, 502, 503, 504) ||
                    error.safeTechnicalDetail?.contains("provider_code=FileAlreadyExists") == true
                if (attempt == 1 || !transient) throw error
                delay(750)
            }
        }
        error("Unreachable upload state")
    }

    private suspend fun uploadAudioOnce(model: FileTranscriptionModel, wav: ByteArray): String = withContext(Dispatchers.IO) {
        val policy = exchange(request("uploads?action=getPolicy&model=${model.modelId}").get().build(), uploadPolicy = true)
            .optJSONObject("data") ?: invalidResponse()
        val uploadHost = policy.requiredString("upload_host")
        if (!trustedResourceUrl(uploadHost)) invalidResponse()
        val directory = policy.requiredString("upload_dir").trim('/')
        if (!directory.matches(Regex("[A-Za-z0-9_./-]+")) || directory.split('/').any { it == ".." }) invalidResponse()
        val fileName = "${UUID.randomUUID()}.wav"
        val objectKey = "$directory/$fileName"
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("OSSAccessKeyId", policy.requiredString("oss_access_key_id"))
            .addFormDataPart("Signature", policy.requiredString("signature"))
            .addFormDataPart("policy", policy.requiredString("policy"))
            .addFormDataPart("x-oss-object-acl", policy.requiredString("x_oss_object_acl"))
            .addFormDataPart("x-oss-forbid-overwrite", policy.requiredString("x_oss_forbid_overwrite"))
            .addFormDataPart("key", objectKey)
            .addFormDataPart("success_action_status", "200")
            .addFormDataPart("file", fileName, wav.toRequestBody("audio/wav".toMediaType())).build()
        // Keep each attempt off potentially stale pooled sockets after a lost upload response.
        val uploadClient = resultClient.newBuilder().connectionPool(ConnectionPool())
            .retryOnConnectionFailure(true).build()
        try {
            val call = uploadClient.newCall(Request.Builder().url(uploadHost).post(body).build())
            call.timeout().timeout(audioUploadTimeoutSeconds(body.contentLength()), TimeUnit.SECONDS)
            execute(call).use { response ->
                if (!response.isSuccessful) {
                    // Read a bounded XML prefix, retain only protocol identifiers, never raw body/URLs.
                    val xml = try { response.peekBody(8192).string() } catch (_: IOException) { "" }
                    coroutineContext.ensureActive()
                    val code = Regex("<Code>([A-Za-z][A-Za-z0-9]{0,79})</Code>").find(xml)?.groupValues?.get(1)
                    val requestId = Regex("<RequestId>([A-Za-z0-9-]{1,128})</RequestId>").find(xml)?.groupValues?.get(1)
                    val message = when {
                        code == "RequestTimeTooSkewed" -> "设备时间与服务器不一致，请校准系统时间后重试"
                        response.code in setOf(401, 403) -> "音频上传被服务器拒绝，请检查百炼权限或临时上传凭证"
                        response.code == 413 -> "音频分段超过服务器上传限制"
                        response.code == 429 -> "音频上传受限，请稍后重试"
                        response.code in 500..599 -> "音频上传服务暂时不可用，请稍后重试"
                        else -> "音频上传失败（HTTP ${response.code}），请查看转写信息"
                    }
                    throw EngineTranscriptionException(message, "FILETRANS_UPLOAD_HTTP_${response.code}",
                        safeTechnicalDetail = buildString {
                            append("stage=upload; http_status=${response.code}")
                            code?.let { append("; provider_code=$it") }
                            requestId?.let { append("; request_id=$it") }
                        })
                }
            }
        } catch (error: EngineTranscriptionException) {
            throw error
        } catch (error: IOException) {
            coroutineContext.ensureActive()
            throw uploadTransportFailure(error, policy = false)
        } finally {
            uploadClient.connectionPool.evictAll()
        }
        "oss://$objectKey"
    }

    suspend fun submit(model: FileTranscriptionModel, audioUrl: String, language: String? = null): String {
        val isTemporaryOss = audioUrl.startsWith("oss://") &&
            audioUrl.removePrefix("oss://").matches(Regex("[A-Za-z0-9_./-]+")) &&
            audioUrl.removePrefix("oss://").split('/').none { it == ".." }
        require(isTemporaryOss || runCatching {
            val url = audioUrl.toHttpUrl()
            url.isHttps && url.username.isEmpty() && url.password.isEmpty()
        }.getOrDefault(false)) {
            "音频必须使用有效的百炼临时文件链接或 HTTPS 文件链接"
        }
        val payload = JSONObject().put("model", model.modelId)
            .put("input", JSONObject().put("file_urls", JSONArray().put(audioUrl)))
            .put("parameters", JSONObject().put("channel_id", JSONArray().put(0)).apply {
                language?.takeIf(String::isNotBlank)?.let { put("language_hints", JSONArray().put(it)) }
            })
        val response = exchange(
            request("services/audio/asr/transcription")
                .header("X-DashScope-Async", "enable")
                .apply { if (isTemporaryOss) header("X-DashScope-OssResourceResolve", "enable") }
                .post(payload.toString().toRequestBody(JSON)).build(),
        )
        val output = response.optJSONObject("output") ?: invalidResponse()
        val taskId = output.optString("task_id")
        if (!TASK_ID.matches(taskId) || output.optString("task_status") !in setOf("PENDING", "RUNNING", "SUCCEEDED")) {
            invalidResponse()
        }
        return taskId
    }

    suspend fun query(taskId: String): FileTranscriptionState {
        require(TASK_ID.matches(taskId)) { "转写任务编号无效" }
        val response = exchange(request("tasks/$taskId").get().build())
        val output = response.optJSONObject("output") ?: invalidResponse()
        if (output.optString("task_id") != taskId) invalidResponse()
        return when (val status = output.optString("task_status")) {
            "PENDING", "RUNNING" -> FileTranscriptionState.Waiting(status)
            "FAILED", "CANCELED" -> FileTranscriptionState.Failed(
                "云端文件转写失败或已取消，请检查音频和文件链接后重试",
                failureDetail(output, response, status),
            )
            "SUCCEEDED" -> {
                val results = output.optJSONArray("results") ?: invalidResponse()
                if (results.length() != 1) invalidResponse()
                val result = results.optJSONObject(0) ?: invalidResponse()
                if (result.optString("subtask_status") != "SUCCEEDED") {
                    FileTranscriptionState.Failed(
                        "云端无法完成此音频，请检查文件链接的有效期、访问权限和格式",
                        failureDetail(result, response, "FAILED"),
                    )
                } else {
                    val url = result.optString("transcription_url")
                    if (!trustedResourceUrl(url)) invalidResponse()
                    val usage = response.optJSONObject("usage")
                    FileTranscriptionState.Ready(url, FileTranscriptionUsage(
                        durationMillis = usage?.nonNegativeNumber("duration")?.let { (it * 1_000).toLong() },
                        inputTokens = usage?.nonNegativeNumber("input_tokens")?.toLong(),
                        outputTokens = usage?.nonNegativeNumber("output_tokens")?.toLong(),
                    ))
                }
            }
            else -> invalidResponse()
        }
    }

    /** Provider result URLs are fetched without the user's API key or application interceptors. */
    suspend fun downloadResult(resultUrl: String): List<TranscriptSegment> = withContext(Dispatchers.IO) {
        if (!trustedResourceUrl(resultUrl)) invalidResponse()
        coroutineContext.ensureActive()
        try {
            execute(resultClient.newCall(Request.Builder().url(resultUrl).get().build())).use { response ->
                if (!response.isSuccessful) throw failure("云端结果暂时无法下载，请重试读取", "FILETRANS_RESULT_HTTP_${response.code}")
                parseTranscript(readBody(response.body?.source() ?: invalidResponse()))
            }
        } catch (error: EngineTranscriptionException) {
            throw error
        } catch (error: IOException) {
            throw failure("无法下载云端转写结果，请检查网络后重试", "FILETRANS_RESULT_NETWORK")
        }
    }

    private fun request(path: String): Request.Builder {
        val key = readApiKey()?.trim()?.takeIf(String::isNotEmpty)
            ?: throw failure("未配置百炼 API Key，请在设置中保存后重试", "FILETRANS_API_KEY_MISSING")
        return Request.Builder().url(requireNotNull(baseUrl.resolve(path)))
            .header("Authorization", "Bearer $key").header("Content-Type", "application/json")
    }

    private fun trustedResourceUrl(url: String): Boolean = validResultUrl(url) || runCatching {
        val parsed = url.toHttpUrl()
        baseUrl.host in setOf("localhost", "127.0.0.1") &&
            parsed.host == baseUrl.host && parsed.port == baseUrl.port
    }.getOrDefault(false)

    private suspend fun exchange(request: Request, uploadPolicy: Boolean = false): JSONObject = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        try {
            val call = apiClient.newCall(request)
            if (uploadPolicy) call.timeout().timeout(90, TimeUnit.SECONDS)
            execute(call).use { response ->
                if (!response.isSuccessful) {
                    val message = when (response.code) {
                        401, 403 -> "百炼 API Key 无效、无权限或地域不匹配"
                        429 -> "百炼服务限流或额度不足，请稍后重试"
                        else -> if (uploadPolicy) "获取上传凭证失败（HTTP ${response.code}），可稍后重试"
                            else "云端文件转写请求失败，请检查配置后重试"
                    }
                    val code = if (uploadPolicy) "FILETRANS_UPLOAD_POLICY_HTTP" else "FILETRANS_HTTP"
                    throw EngineTranscriptionException(message, "${code}_${response.code}",
                        safeTechnicalDetail = if (uploadPolicy) "stage=upload_policy; http_status=${response.code}" else null)
                }
                val raw = readBody(response.body?.source() ?: invalidResponse())
                try { JSONObject(raw) } catch (_: JSONException) { invalidResponse() }
            }
        } catch (error: EngineTranscriptionException) {
            throw error
        } catch (error: IOException) {
            coroutineContext.ensureActive()
            if (uploadPolicy) throw uploadTransportFailure(error, policy = true)
            throw failure("无法连接文件转写服务，请检查网络后重试", "FILETRANS_NETWORK")
        }
    }

    private fun uploadTransportFailure(error: IOException, policy: Boolean): EngineTranscriptionException {
        val operation = if (policy) "获取上传凭证" else "音频上传"
        val (category, message) = when (error) {
            is InterruptedIOException -> "TIMEOUT" to "${operation}超时，已自动重试一次；请稍后重试"
            is UnknownHostException -> "DNS" to "无法解析地址，请检查网络或代理的 DNS 设置"
            is SSLException -> "TLS" to "安全连接失败，请检查系统时间或网络代理"
            else -> "NETWORK" to "${operation}连接中断，已自动重试一次；请检查网络后重试"
        }
        val stage = if (policy) "upload_policy" else "upload"
        val prefix = if (policy) "FILETRANS_UPLOAD_POLICY" else "FILETRANS_UPLOAD"
        return EngineTranscriptionException(message, "${prefix}_$category",
            safeTechnicalDetail = "stage=$stage; category=$category")
    }

    companion object {
        // Scope the size allowance to the whole upload. Connect and no-progress limits still apply.
        internal fun audioUploadTimeoutSeconds(contentBytes: Long): Long {
            val bytesPerSecond = 32L * 1024
            val additionalBytes = (contentBytes.coerceAtLeast(0L) - 1024L * 1024).coerceAtLeast(0L)
            val additionalSeconds = (additionalBytes / bytesPerSecond).coerceAtMost(300L)
            return 180L + additionalSeconds
        }

        // Only protocol metadata is retained. Never retain a provider message, audio URL or body.
        private fun failureDetail(error: JSONObject, response: JSONObject, status: String): String = buildString {
            append("status=").append(status)
            val code = error.optString("code").ifBlank { response.optString("code") }
            if (code in setOf("SUCCESS_WITH_NO_VALID_FRAGMENT", "ASR_RESPONSE_HAVE_NO_WORDS", "FILE_DOWNLOAD_FAILED", "FILE_CHECK_FAILED", "Arrearage") ||
                code.matches(Regex("(?:InvalidFile|InvalidParameter|BadRequest|AccessDenied|InternalError|Throttling|LimitExceeded|QuotaExhausted|ServiceUnavailable|ModelNotFound|ModelNotSupported|DataInspectionFailed|Audio|Unsupported)[A-Za-z0-9_.]{0,80}"))) {
                append("; provider_code=").append(code)
            }
            for ((label, value) in listOf("task_id" to response.optJSONObject("output")?.optString("task_id"),
                "request_id" to response.optString("request_id"))) {
                if (value != null && value.matches(Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"))) {
                    append("; ").append(label).append('=').append(value)
                }
            }
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        private suspend fun execute(call: Call): Response = suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
                override fun onResponse(call: Call, response: Response) {
                    continuation.resume(response) { response.close() }
                }
            })
        }
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val TASK_ID = Regex("[A-Za-z0-9_-]{1,128}")
        private const val MAX_RESPONSE_BYTES = 16L * 1024 * 1024

        fun parseTranscript(raw: String): List<TranscriptSegment> = try {
            val transcripts = JSONObject(raw).getJSONArray("transcripts")
            if (transcripts.length() != 1) invalidResponse()
            val transcript = transcripts.getJSONObject(0)
            if (transcript.getInt("channel_id") != 0) invalidResponse()
            val sentences = transcript.getJSONArray("sentences")
            val segments = (0 until sentences.length()).map { index ->
                val sentence = sentences.getJSONObject(index)
                val start = sentence.getLong("begin_time")
                val end = sentence.getLong("end_time")
                if (start < 0 || end < start) invalidResponse()
                TranscriptSegment(start, end, sentence.getString("text").trim())
            }.filter { it.text.isNotEmpty() }
            if (segments.isEmpty()) throw failure("云端未识别到文字，请核对音频后重试", "FILETRANS_EMPTY_TRANSCRIPT")
            segments
        } catch (error: EngineTranscriptionException) {
            throw error
        } catch (error: Exception) {
            invalidResponse()
        }

        private fun validResultUrl(url: String): Boolean = runCatching {
            val parsed = url.toHttpUrl()
            parsed.isHttps && parsed.username.isEmpty() && parsed.password.isEmpty() &&
                parsed.host.endsWith(".aliyuncs.com") && parsed.host.contains(".oss-")
        }.getOrDefault(false)

        private fun readBody(source: okio.BufferedSource): String {
            if (source.request(MAX_RESPONSE_BYTES + 1)) invalidResponse()
            return source.readUtf8()
        }

        private fun JSONObject.nonNegativeNumber(name: String): Double? =
            (opt(name) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 }

        private fun JSONObject.requiredString(name: String): String =
            (opt(name) as? String)?.takeIf(String::isNotBlank) ?: invalidResponse()

        private fun failure(message: String, code: String) = EngineTranscriptionException(
            userMessage = message, errorCode = code,
        )

        private fun invalidResponse(): Nothing = throw failure(
            "云端文件转写返回格式异常，请稍后重试", "FILETRANS_RESPONSE_INVALID",
        )
    }
}
