package com.luxwatch.gadget.customapi

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * Pure helpers for the user-configured OpenAI-compatible backend.
 * The base URL is used exactly as typed: http:// and https://, custom
 * ports and paths are all kept (never rewritten to https).
 */
object CustomApiCore {

    /** Trims whitespace and trailing slashes; keeps scheme/host/port/path as typed. */
    fun normalizeBase(base: String): String = base.trim().trimEnd('/')

    /** Joins [base] and [path] with exactly one slash, whatever the user typed. */
    fun endpoint(base: String, path: String): String =
        normalizeBase(base) + "/" + path.trim().trimStart('/')

    /** Null when usable, else a Chinese explanation. Accepts http and https. */
    fun baseError(base: String): String? {
        val b = normalizeBase(base)
        if (b.isEmpty()) return "请先填连接地址"
        val uri = runCatching { URI(b) }.getOrNull() ?: return "连接地址格式不对"
        if (uri.scheme != "http" && uri.scheme != "https") {
            return "地址要以 http:// 或 https:// 开头"
        }
        if (uri.host.isNullOrBlank()) return "连接地址缺少主机名或 IP"
        return null
    }

    /**
     * Transcription endpoint: a blank setting means {base}/audio/transcriptions;
     * a full URL ending in /transcriptions is used as-is; anything else is
     * treated as a base URL to append /audio/transcriptions to.
     */
    fun transcribeEndpoint(base: String, configured: String): String {
        val c = configured.trim()
        return when {
            c.isEmpty() -> endpoint(base, "audio/transcriptions")
            c.trimEnd('/').endsWith("/transcriptions") -> c.trimEnd('/')
            else -> endpoint(c, "audio/transcriptions")
        }
    }

    fun chatBody(model: String, messages: List<Pair<String, String>>): String {
        val arr = JSONArray()
        for ((role, content) in messages) {
            arr.put(JSONObject().put("role", role).put("content", content))
        }
        return JSONObject()
            .put("model", model)
            .put("messages", arr)
            .put("stream", true)
            .toString()
    }

    /** One SSE line -> the text delta it carries, or null (keep-alive, [DONE], role-only…). */
    fun sseDelta(line: String): String? {
        val t = line.trim()
        if (!t.startsWith("data:")) return null
        val data = t.removePrefix("data:").trim()
        if (data.isEmpty() || data == "[DONE]") return null
        val obj = runCatching { JSONObject(data) }.getOrNull() ?: return null
        val choice = obj.optJSONArray("choices")?.optJSONObject(0) ?: return null
        val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: return null
        val content = delta.optString("content", "")
        return content.ifEmpty { null }
    }

    /** True when a /models response lists [model]; null when it can't be read. */
    fun modelsContains(json: String, model: String): Boolean? {
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val data = obj.optJSONArray("data") ?: return null
        for (i in 0 until data.length()) {
            if (data.optJSONObject(i)?.optString("id") == model) return true
        }
        return false
    }

    /** Chinese, user-readable explanation of an HTTP error from the custom API. */
    fun httpError(status: Int, body: String?): String {
        val detail = body?.let {
            runCatching {
                JSONObject(it).optJSONObject("error")?.optString("message")?.takeIf { m -> m.isNotBlank() }
            }.getOrNull()
        }
        val base = when (status) {
            400 -> "请求被拒绝（400），检查模型名和地址"
            401, 403 -> "API Key 不对或没填（$status）"
            404 -> "找不到接口或模型（404），检查地址和模型名"
            408, 504 -> "服务器超时（$status），模型可能还在装载，稍后再试"
            429 -> "请求太频繁（429），稍后再试"
            in 500..599 -> "服务器出错（$status），检查你部署的服务是否在运行"
            else -> "请求失败（$status）"
        }
        return if (detail != null) "$base：${detail.take(120)}" else base
    }
}
