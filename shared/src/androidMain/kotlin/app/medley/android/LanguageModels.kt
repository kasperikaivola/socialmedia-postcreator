package app.medley.android

import android.util.Log
import app.medley.platform.LanguageModel
import app.medley.platform.SettingsStore
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL

/**
 * Gemini Nano, which recent flagship phones carry as part of the system. Used only if the phone already
 * has it: the app never starts a large download on its own.
 */
class GeminiNano : LanguageModel {
    private val client by lazy { Generation.getClient() }

    override suspend fun isAvailable() = attempt { client.checkStatus() == FeatureStatus.AVAILABLE } ?: false

    override suspend fun reply(prompt: String): String? = attempt {
        client.generateContent(generateContentRequest(TextPart(prompt)) { temperature = 0f; topK = 1; maxOutputTokens = 200 }).candidates.firstOrNull()?.text
    }

    private inline fun <T> attempt(block: () -> T?): T? = try { block() } catch (e: CancellationException) { throw e } catch (e: Throwable) {
        Log.i("Medley", "Gemini Nano not used: ${e.message}"); null
    }
}

/** Any service with an OpenAI-compatible chat endpoint. Off until the user fills it in. */
class CloudModel(private val settings: SettingsStore) : LanguageModel {
    override suspend fun isAvailable() = settings.loadCloud().isComplete

    override suspend fun reply(prompt: String): String? {
        val s = settings.loadCloud()
        if (!s.isComplete) return null
        return try {
            runInterruptible(Dispatchers.IO) {
                val url = URL(s.endpoint.trimEnd('/').let { if (it.endsWith("/chat/completions")) it else "$it/chat/completions" })
                val c = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; doOutput = true; connectTimeout = 4000; readTimeout = 7000
                    instanceFollowRedirects = false // Never carry the key to another address.
                    setRequestProperty("Content-Type", "application/json")
                    if (s.key.isNotEmpty()) setRequestProperty("Authorization", "Bearer ${s.key}")
                }
                try {
                    val body = JsonObject(mapOf("model" to JsonPrimitive(s.model), "messages" to JsonArray(listOf(
                        JsonObject(mapOf("role" to JsonPrimitive("user"), "content" to JsonPrimitive(prompt)))))))
                    c.outputStream.use { it.write(body.toString().encodeToByteArray()) }
                    if (c.responseCode != 200) { Log.w("Medley", "Cloud model answered ${c.responseCode}"); return@runInterruptible null }
                    val answer = c.inputStream.use { it.readBytes().decodeToString() }
                    Json.parseToJsonElement(answer).jsonObject["choices"]!!.jsonArray[0].jsonObject["message"]!!.jsonObject["content"]!!.jsonPrimitive.content
                } finally { c.disconnect() }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("Medley", "Cloud model failed: ${e.message}"); null }
    }
}
