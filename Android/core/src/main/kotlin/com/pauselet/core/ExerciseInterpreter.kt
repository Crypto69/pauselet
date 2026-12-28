package com.pauselet.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Turns free text into exercises using something cleverer than the built-in
 * parser. An interface so the import screen can be driven by a stub in tests
 * without a network or an API key.
 */
fun interface ExerciseInterpreting {
    /**
     * Interprets [text], or throws [AIImportException].
     *
     * Implementations return rows already passed through
     * [Exercise.normalized], so a caller can never receive an exercise the
     * editor would reject however the model answered.
     */
    suspend fun interpret(text: String): List<Exercise>
}

/**
 * The models offered for interpreting exercise text. A short list rather than
 * a free-text field: a typo in a model name surfaces as an opaque API error.
 */
enum class AIImportModel(val rawValue: String, val title: String, val detail: String) {
    NANO(
        "gpt-5-nano", "GPT-5 nano (cheapest, but slow)",
        "Cheapest, but often takes 30 seconds or more to answer.",
    ),
    LUNA(
        "gpt-5.6-luna", "GPT-5.6 Luna (recommended)",
        "Reads flowing prose well and answers in a few seconds.",
    ),
    MINI(
        "gpt-5-mini", "GPT-5 mini",
        "Better with unusual wording or long programmes.",
    );

    companion object {
        /**
         * The one used when the user has not chosen. Deliberately not the
         * cheapest: nano took 31 s on a three-exercise paragraph, Luna 6 s.
         */
        val default = LUNA

        /**
         * Resolves the stored setting, falling back to the default for `null`
         * or for a model that has since been retired.
         */
        fun resolve(identifier: String?): AIImportModel =
            entries.firstOrNull { it.rawValue == identifier } ?: default
    }
}

/**
 * Something went wrong talking to OpenAI, phrased for the person who pasted
 * the text rather than for a log.
 */
sealed class AIImportException(message: String) : Exception(message) {
    class MissingKey :
        AIImportException("Add an OpenAI API key in Settings to interpret text with AI.")
    class Unauthorized : AIImportException("That API key was rejected. Check it in Settings.")
    class RateLimited :
        AIImportException("OpenAI is rate limiting this key. Try again in a moment.")
    class Offline :
        AIImportException("No connection to OpenAI. The built-in parser still works.")
    class TimedOut :
        AIImportException("OpenAI took too long to answer. Try again, or use Read Text.")
    class Server(val status: Int, detail: String?) :
        AIImportException(detail ?: "OpenAI returned an error ($status).")
    class UnreadableResponse : AIImportException("OpenAI's reply could not be read.")
    class NothingFound : AIImportException("No exercises were found in that text.")
}

/** The one HTTP call the app can make, behind a seam so tests make none. */
fun interface HttpPosting {
    class Response(val status: Int, val body: String)

    /** Throws [SocketTimeoutException] when slow, another [IOException] when unreachable. */
    suspend fun post(url: String, headers: Map<String, String>, body: String): Response
}

/** [HttpPosting] over the platform's own HTTPS client. */
class UrlConnectionHttp(private val timeout: Duration) : HttpPosting {
    override suspend fun post(
        url: String, headers: Map<String, String>, body: String,
    ): HttpPosting.Response = runInterruptible(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = timeout.toMillis().toInt()
            connection.readTimeout = timeout.toMillis().toInt()
            // The key goes to the address it was meant for and nowhere else.
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            for ((name, value) in headers) connection.setRequestProperty(name, value)
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            HttpPosting.Response(status, stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * Interprets exercise text with OpenAI's Responses API, using Structured
 * Outputs so the reply is guaranteed to match the schema below rather than
 * being prose we then have to salvage.
 */
class OpenAIExerciseInterpreter(
    private val apiKey: String,
    private val model: AIImportModel = AIImportModel.default,
    // Generous: a reasoning model working through a whole programme regularly
    // takes over 30 seconds.
    private val http: HttpPosting = UrlConnectionHttp(Duration.ofSeconds(120)),
    private val endpoint: String = "https://api.openai.com/v1/responses",
) : ExerciseInterpreting {

    override suspend fun interpret(text: String): List<Exercise> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw AIImportException.NothingFound()
        if (apiKey.isEmpty()) throw AIImportException.MissingKey()

        val response = try {
            http.post(
                endpoint,
                mapOf("Content-Type" to "application/json", "Authorization" to "Bearer $apiKey"),
                requestBody(trimmed),
            )
        } catch (_: SocketTimeoutException) {
            // Reachable but slow. Reporting that as a connection fault sends
            // people to check a network that was never broken.
            throw AIImportException.TimedOut()
        } catch (_: IOException) {
            throw AIImportException.Offline()
        }

        when (response.status) {
            in 200..299 -> Unit
            401, 403 -> throw AIImportException.Unauthorized()
            429 -> throw AIImportException.RateLimited()
            else -> throw AIImportException.Server(response.status, errorMessage(response.body))
        }
        return Exercise.normalized(decode(structuredText(response.body)))
            ?: throw AIImportException.NothingFound()
    }

    // MARK: Request

    internal fun requestBody(text: String): String = buildJsonObject {
        put("model", model.rawValue)
        putJsonArray("input") {
            add(buildJsonObject { put("role", "system"); put("content", SYSTEM_PROMPT) })
            add(buildJsonObject { put("role", "user"); put("content", text) })
        }
        putJsonObject("text") {
            putJsonObject("format") {
                put("type", "json_schema")
                put("name", "exercises")
                put("strict", true)
                put("schema", schema)
            }
        }
    }.toString()

    companion object {
        /**
         * Extraction, not authoring. The model must not invent a hold time
         * that was never prescribed: a wrong number here becomes a wrong
         * instruction during someone's rehabilitation.
         */
        internal val SYSTEM_PROMPT = """
            You convert physiotherapy exercise instructions into structured data.

            Rules:
            - Extract only what the text states. Never invent or infer timings.
            - When a value is not stated use these defaults: sets 1, reps 10, holdSeconds 0, restBetweenRepsSeconds 0, restBetweenSetsSeconds 0.
            - All durations are in whole seconds. Convert minutes.
            - "name" is a short exercise name, without counts or timings.
            - "instructions" is any remaining guidance on how to perform it, verbatim where possible, or an empty string.
            - One object per distinct exercise, in the order given.
            - If the text describes no exercises, return an empty array.
        """.trimIndent()

        private val fields = listOf(
            "name" to "string", "instructions" to "string", "sets" to "integer",
            "reps" to "integer", "holdSeconds" to "integer",
            "restBetweenRepsSeconds" to "integer", "restBetweenSetsSeconds" to "integer",
        )

        /**
         * Mirrors [Exercise]'s stored fields. `strict` requires every property
         * to be listed as required and additional ones forbidden, so the reply
         * always decodes.
         */
        internal val schema: JsonObject = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonArray("required") { add("exercises") }
            putJsonObject("properties") {
                putJsonObject("exercises") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "object")
                        put("additionalProperties", false)
                        putJsonArray("required") { fields.forEach { add(it.first) } }
                        putJsonObject("properties") {
                            for ((name, type) in fields) putJsonObject(name) { put("type", type) }
                        }
                    }
                }
            }
        }

        // MARK: Response

        /**
         * Digs the JSON string out of the Responses envelope. `output_text` is
         * the convenience field; the walk over `output` is the documented
         * shape and the fallback when it is absent.
         */
        internal fun structuredText(body: String): String {
            val root = parseObject(body) ?: throw AIImportException.UnreadableResponse()
            root.text("output_text")?.let { return it }
            return (root["output"] as? JsonArray).orEmpty()
                .flatMap { ((it as? JsonObject)?.get("content") as? JsonArray).orEmpty() }
                .firstNotNullOfOrNull { (it as? JsonObject)?.text("text") }
                ?: throw AIImportException.UnreadableResponse()
        }

        /**
         * Decodes the model's payload into exercises, field by field: the
         * model does not send an `id` and must never be able to set one.
         */
        internal fun decode(payload: String): List<Exercise> {
            val rows = parseObject(payload)?.get("exercises") as? JsonArray
                ?: throw AIImportException.UnreadableResponse()
            return rows.mapNotNull { element ->
                val row = element as? JsonObject ?: return@mapNotNull null
                val name = row.string("name") ?: return@mapNotNull null
                Exercise(
                    name = name,
                    instructions = row.string("instructions").orEmpty(),
                    sets = integer(row["sets"]) ?: 1,
                    reps = integer(row["reps"]) ?: 10,
                    holdSeconds = integer(row["holdSeconds"]) ?: 0,
                    restBetweenRepsSeconds = integer(row["restBetweenRepsSeconds"]) ?: 0,
                    restBetweenSetsSeconds = integer(row["restBetweenSetsSeconds"]) ?: 0,
                )
            }
        }

        /**
         * Accepts a number written as a JSON number or as a string: models are
         * not always consistent. An absurd one is clamped, and
         * [Exercise.normalized] brings it into range.
         */
        private fun integer(value: JsonElement?): Int? {
            val primitive = value as? JsonPrimitive ?: return null
            if (primitive.isString) return primitive.content.toLongOrNull()?.toClampedInt()
            return primitive.content.toDoubleOrNull()?.takeIf { !it.isNaN() }?.toInt()
        }

        /** The human-readable half of an OpenAI error body, when there is one. */
        internal fun errorMessage(body: String): String? =
            (parseObject(body)?.get("error") as? JsonObject)?.string("message")

        private fun parseObject(text: String): JsonObject? = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        }

        private fun JsonObject.string(name: String): String? =
            (get(name) as? JsonPrimitive)?.takeIf { it.isString && it != JsonNull }?.content

        private fun JsonObject.text(name: String): String? = string(name)?.ifEmpty { null }
    }
}
