package com.luxwatch.gadget

import com.luxwatch.gadget.customapi.CustomApiCore
import com.luxwatch.gadget.noise.VoiceNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** User-configured OpenAI-compatible backend settings (Key stored encrypted). */
data class CustomApiConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    /** Blank = {baseUrl}/audio/transcriptions. */
    val transcribeUrl: String = "",
    val transcribeModel: String = "whisper-1",
) {
    val isComplete: Boolean get() = baseUrl.isNotBlank() && model.isNotBlank()
}

/** A failure with a Chinese, user-readable message. */
class CustomApiError(message: String) : Exception(message)

/**
 * Talks to the user's own OpenAI-compatible service exactly at the address
 * they typed (http:// LAN addresses included, never rewritten to https).
 * Timeouts are generous: a local model may need ~20 s to load on first use.
 */
class CustomApiClient(private val config: CustomApiConfig) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(300, TimeUnit.SECONDS)
        .build()

    private fun request(url: String): Request.Builder {
        val b = Request.Builder().url(url)
        if (config.apiKey.isNotBlank()) b.header("Authorization", "Bearer ${config.apiKey}")
        return b
    }

    private fun checkBase() {
        CustomApiCore.baseError(config.baseUrl)?.let { throw CustomApiError(it) }
        if (config.model.isBlank()) throw CustomApiError("请先填模型名")
    }

    private fun friendly(e: IOException): CustomApiError = when (e) {
        is UnknownHostException -> CustomApiError("找不到这个地址，检查 IP/域名和手表网络")
        is ConnectException -> CustomApiError("连不上服务器，检查地址、端口和服务是否在运行")
        is SocketTimeoutException -> CustomApiError("等待超时，模型可能还在装载或服务没响应，稍后再试")
        else -> CustomApiError("网络出错：${e.message ?: e.javaClass.simpleName}")
    }

    /** GET /models; returns a Chinese result line. Throws [CustomApiError]. */
    suspend fun testConnection(): String = withContext(Dispatchers.IO) {
        checkBase()
        val url = CustomApiCore.endpoint(config.baseUrl, "models")
        try {
            http.newCall(request(url).get().build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw CustomApiError(CustomApiCore.httpError(resp.code, body))
                when (CustomApiCore.modelsContains(body, config.model)) {
                    true -> "连接成功，模型「${config.model}」可用"
                    false -> "连上了，但模型列表里没有「${config.model}」，检查模型名"
                    null -> "连接成功（服务器没返回标准模型列表）"
                }
            }
        } catch (e: IOException) {
            throw friendly(e)
        }
    }

    /**
     * POST /chat/completions with SSE streaming. [messages] is (role, content)
     * pairs including recent context. Deltas arrive via [onDelta] on IO thread.
     */
    suspend fun chat(
        messages: List<Pair<String, String>>,
        onDelta: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        checkBase()
        val url = CustomApiCore.endpoint(config.baseUrl, "chat/completions")
        val body = CustomApiCore.chatBody(config.model, messages)
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val full = StringBuilder()
        try {
            http.newCall(
                request(url).post(body).header("Accept", "text/event-stream").build(),
            ).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw CustomApiError(CustomApiCore.httpError(resp.code, resp.body?.string()))
                }
                val source = resp.body?.source() ?: throw CustomApiError("服务器没有返回内容")
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    val delta = CustomApiCore.sseDelta(line) ?: continue
                    full.append(delta)
                    onDelta(full.toString())
                }
            }
        } catch (e: IOException) {
            // A stream that already produced text is still a usable reply.
            if (full.isEmpty()) throw friendly(e)
        }
        full.toString()
    }

    /**
     * POST {transcribe endpoint} (OpenAI-compatible multipart) with the
     * recording as WAV. Throws [CustomApiError] when unsupported/failed —
     * the caller offers text input instead of pretending voice worked.
     */
    suspend fun transcribe(pcm: ByteArray): String = withContext(Dispatchers.IO) {
        checkBase()
        val url = CustomApiCore.transcribeEndpoint(config.baseUrl, config.transcribeUrl)
        val wav = VoiceNote.wav(pcm, AudioCapture.SAMPLE_RATE)
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart(
                "file", "voice.wav",
                wav.toRequestBody("audio/wav".toMediaType()),
            )
            .addFormDataPart("model", config.transcribeModel.ifBlank { "whisper-1" })
            .build()
        try {
            http.newCall(request(url).post(multipart).build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw CustomApiError(
                        "语音转写失败：" + CustomApiCore.httpError(resp.code, body) +
                            "。这个服务可能不支持转写，可以改用文字输入",
                    )
                }
                val text = runCatching { JSONObject(body).optString("text") }.getOrDefault("")
                if (text.isBlank()) throw CustomApiError("语音转写没听清，可以再说一次或改用文字输入")
                text.trim()
            }
        } catch (e: IOException) {
            throw CustomApiError("语音转写连不上：${friendly(e).message}。可以改用文字输入")
        }
    }
}
