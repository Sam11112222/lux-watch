package com.luxwatch.gadget.customapi

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL

class CustomApiCoreTest {

    @Test fun httpLanBaseKeptAsTyped() {
        val base = "http://192.168.31.141:8080/v1"
        assertNull(CustomApiCore.baseError(base))
        assertEquals("$base/chat/completions", CustomApiCore.endpoint(base, "chat/completions"))
        assertEquals("$base/models", CustomApiCore.endpoint("$base/", "/models"))
        assertEquals("$base/audio/transcriptions", CustomApiCore.transcribeEndpoint(base, ""))
    }

    @Test fun httpsAndCustomPath() {
        assertNull(CustomApiCore.baseError("https://example.com:8443/api/v1/"))
        assertEquals(
            "https://example.com:8443/api/v1/models",
            CustomApiCore.endpoint("https://example.com:8443/api/v1/", "models"),
        )
        assertTrue(CustomApiCore.baseError("192.168.1.1:8080/v1") != null)
        assertTrue(CustomApiCore.baseError("") != null)
    }

    @Test fun transcribeUrlVariants() {
        assertEquals(
            "http://h:1/v1/audio/transcriptions",
            CustomApiCore.transcribeEndpoint("http://h:1/v1", "http://h:1/v1/audio/transcriptions"),
        )
        assertEquals(
            "http://other:2/audio/transcriptions",
            CustomApiCore.transcribeEndpoint("http://h:1/v1", "http://other:2/"),
        )
    }

    @Test fun sseParsing() {
        assertEquals("你好", CustomApiCore.sseDelta("""data: {"choices":[{"delta":{"content":"你好"}}]}"""))
        assertNull(CustomApiCore.sseDelta("data: [DONE]"))
        assertNull(CustomApiCore.sseDelta(": keep-alive"))
        assertNull(CustomApiCore.sseDelta("""data: {"choices":[{"delta":{"role":"assistant"}}]}"""))
        assertNull(CustomApiCore.sseDelta("not sse"))
    }

    @Test fun chatBodyAndModels() {
        val body = CustomApiCore.chatBody("m1", listOf("user" to "hi", "assistant" to "yo"))
        assertTrue(body.contains("\"model\":\"m1\""))
        assertTrue(body.contains("\"stream\":true"))
        assertEquals(true, CustomApiCore.modelsContains("""{"data":[{"id":"m1"}]}""", "m1"))
        assertEquals(false, CustomApiCore.modelsContains("""{"data":[{"id":"x"}]}""", "m1"))
        assertNull(CustomApiCore.modelsContains("nope", "m1"))
    }

    @Test fun httpErrorsChinese() {
        assertTrue(CustomApiCore.httpError(401, null).contains("API Key"))
        assertTrue(CustomApiCore.httpError(404, """{"error":{"message":"model not found"}}""").contains("model not found"))
    }

    /** End-to-end against a local mock: request shape + SSE stream assembly. */
    @Test fun mockServerChatStream() {
        var seenPath: String? = null
        var seenAuth: String? = null
        var seenBody: String? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { ex ->
            seenPath = ex.requestURI.path
            seenAuth = ex.requestHeaders.getFirst("Authorization")
            seenBody = ex.requestBody.readBytes().decodeToString()
            val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"你\"}}]}\n\n" +
                "data: {\"choices\":[{\"delta\":{\"content\":\"好\"}}]}\n\n" +
                "data: [DONE]\n\n"
            val bytes = sse.toByteArray()
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}/v1/"
            val url = URL(CustomApiCore.endpoint(base, "chat/completions"))
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Authorization", "Bearer test-key")
            conn.doOutput = true
            conn.outputStream.use {
                it.write(CustomApiCore.chatBody("m1", listOf("user" to "hi")).toByteArray())
            }
            val text = StringBuilder()
            conn.inputStream.bufferedReader().forEachLine { line ->
                CustomApiCore.sseDelta(line)?.let { text.append(it) }
            }
            assertEquals("你好", text.toString())
            assertEquals("/v1/chat/completions", seenPath)
            assertEquals("Bearer test-key", seenAuth)
            assertTrue(seenBody!!.contains("\"stream\":true"))
        } finally {
            server.stop(0)
        }
    }
}
