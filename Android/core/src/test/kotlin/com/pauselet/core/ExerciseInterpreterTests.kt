package com.pauselet.core

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/**
 * Decoding a model's reply: the shapes OpenAI actually returns, and (the part
 * that matters) that nothing the model says can produce an exercise the editor
 * would have refused.
 */
class ExerciseInterpreterTests {

    // MARK: - Model choice

    /**
     * The default is chosen for responsiveness, not unit price: measured on a
     * three-exercise paragraph, nano took 31 s against Luna's 6 s, and a
     * 30-second wait defeats the point of pasting instead of typing.
     */
    @Test
    fun theDefaultModelIsLuna() {
        assertEquals(AIImportModel.LUNA, AIImportModel.default)
        assertEquals("gpt-5.6-luna", AIImportModel.LUNA.rawValue)
    }

    @Test
    fun everyOfferedModelIdIsSpelledCorrectly() {
        assertEquals(
            listOf("gpt-5-nano", "gpt-5.6-luna", "gpt-5-mini"),
            AIImportModel.entries.map { it.rawValue },
            "A typo here reaches the user as an opaque API error",
        )
    }

    @Test
    fun anUnsetOrRetiredModelFallsBackToTheDefault() {
        assertEquals(AIImportModel.default, AIImportModel.resolve(null), "Never chosen")
        assertEquals(AIImportModel.MINI, AIImportModel.resolve("gpt-5-mini"))
        assertEquals(AIImportModel.LUNA, AIImportModel.resolve("gpt-5.6-luna"))
        assertEquals(
            AIImportModel.default, AIImportModel.resolve("gpt-4.1-mini"),
            "A model dropped from the list falls back rather than erroring",
        )
        assertEquals(
            AIImportModel.default, AIImportModel.resolve("gpt-3-imaginary"),
            "A model that no longer exists must not become an opaque API error",
        )
    }

    // MARK: - Reading the envelope

    @Test
    fun readsTheOutputTextConvenienceField() {
        val body = """{"output_text": "{\"exercises\":[]}"}"""
        assertEquals("""{"exercises":[]}""", OpenAIExerciseInterpreter.structuredText(body))
    }

    @Test
    fun fallsBackToWalkingTheOutputArray() {
        val body = """
            {"output": [{"content": [{"type": "output_text", "text": "{\"exercises\":[]}"}]}]}
        """
        assertEquals("""{"exercises":[]}""", OpenAIExerciseInterpreter.structuredText(body))
    }

    @Test
    fun anUnrecognisableEnvelopeThrows() {
        assertFailsWith<AIImportException.UnreadableResponse> {
            OpenAIExerciseInterpreter.structuredText("nonsense")
        }
    }

    @Test
    fun readsTheErrorMessageFromAFailureBody() {
        val body = """{"error": {"message": "Incorrect API key provided."}}"""
        assertEquals("Incorrect API key provided.", OpenAIExerciseInterpreter.errorMessage(body))
    }

    // MARK: - Decoding exercises

    @Test
    fun decodesAWellFormedReply() {
        val payload = """
            {"exercises": [
              {"name": "Chin tucks", "instructions": "Keep your chin level.",
               "sets": 3, "reps": 10, "holdSeconds": 5,
               "restBetweenRepsSeconds": 0, "restBetweenSetsSeconds": 30}
            ]}
        """
        val exercise = OpenAIExerciseInterpreter.decode(payload).first()
        assertEquals("Chin tucks", exercise.name)
        assertEquals("Keep your chin level.", exercise.instructions)
        assertEquals(3, exercise.sets)
        assertEquals(10, exercise.reps)
        assertEquals(5, exercise.holdSeconds)
        assertEquals(30, exercise.restBetweenSetsSeconds)
    }

    @Test
    fun countsQuotedAsStringsStillDecode() {
        val payload = """{"exercises": [{"name": "Squats", "sets": "4", "reps": "12"}]}"""
        val decoded = OpenAIExerciseInterpreter.decode(payload)
        assertEquals(4, decoded.first().sets)
        assertEquals(12, decoded.first().reps)
    }

    @Test
    fun missingFieldsFallBackToTheEditorDefaults() {
        val payload = """{"exercises": [{"name": "Squats"}]}"""
        val exercise = OpenAIExerciseInterpreter.decode(payload).first()
        assertEquals(1, exercise.sets, "One set unless the text says otherwise")
        assertEquals(10, exercise.reps)
        assertEquals(0, exercise.holdSeconds)
    }

    /**
     * The model does not send an id and must not be able to: identity is the
     * app's to assign, or two imports could collide in the editor.
     */
    @Test
    fun eachDecodedExerciseGetsAFreshIdentity() {
        val payload = """{"exercises": [{"name": "A"}, {"name": "B"}]}"""
        val decoded = OpenAIExerciseInterpreter.decode(payload)
        assertEquals(2, decoded.map { it.id }.toSet().size)
    }

    // MARK: - Never trust the model

    /**
     * A reply with impossible numbers must be clamped or dropped by
     * [Exercise.normalized], never handed to the editor as-is.
     */
    @Test
    fun hostileValuesAreClampedOrDropped() {
        val payload = """
            {"exercises": [
              {"name": "Overlong hold", "sets": 3, "reps": 10, "holdSeconds": 99999},
              {"name": "Negative rest", "sets": 3, "reps": 10, "restBetweenSetsSeconds": -5},
              {"name": "   ", "sets": 3, "reps": 10},
              {"name": "No sets", "sets": 0, "reps": 10}
            ]}
        """
        val decoded = OpenAIExerciseInterpreter.decode(payload)
        val normalized = Exercise.normalized(decoded).orEmpty()

        assertEquals(
            listOf("Overlong hold", "Negative rest"), normalized.map { it.name },
            "The nameless and zero-set rows are dropped",
        )
        assertEquals(Exercise.holdRange.last, normalized[0].holdSeconds, "Clamped")
        assertEquals(0, normalized[1].restBetweenSetsSeconds, "Negative rest clamped to zero")
        assertTrue(normalized.all { it.isValid })
    }

    /**
     * A number too large for an Int must decode and be brought into range, not
     * crash or be lost.
     */
    @Test
    fun anAbsurdlyLargeCountDoesNotCrash() {
        val payload = """
            {"exercises": [
              {"name": "Squats", "sets": 100000000000000000000000, "reps": 1e30},
              {"name": "Negative", "sets": 3, "reps": -1e30}
            ]}
        """
        val decoded = OpenAIExerciseInterpreter.decode(payload)
        val normalized = assertNotNull(Exercise.normalized(decoded))
        assertEquals(
            listOf("Squats"), normalized.map { it.name }, "A negative count is not performable",
        )
        assertEquals(Exercise.setsRange.last, normalized[0].sets)
        assertEquals(Exercise.repsRange.last, normalized[0].reps)
    }

    @Test
    fun anEmptyExerciseListDecodesToNothing() {
        assertTrue(OpenAIExerciseInterpreter.decode("""{"exercises": []}""").isEmpty())
    }

    // MARK: - Guardrails before the network

    @Test
    fun anEmptyKeyIsRefusedWithoutCallingOut() = runTest {
        val http = StubHttp()
        assertFailsWith<AIImportException.MissingKey> {
            OpenAIExerciseInterpreter(apiKey = "", http = http).interpret("3 x 10 squats")
        }
        assertEquals(0, http.requests.size)
    }

    @Test
    fun emptyTextIsRefusedWithoutCallingOut() = runTest {
        val http = StubHttp()
        assertFailsWith<AIImportException.NothingFound> {
            OpenAIExerciseInterpreter(apiKey = "sk-test", http = http).interpret("   ")
        }
        assertEquals(0, http.requests.size)
    }

    /**
     * A slow answer is not a missing network. Reasoning models regularly take
     * over 30 seconds on a full programme, and reporting that as "check your
     * connection" sends people to debug a network that was never broken.
     */
    @Test
    fun aTimeoutIsNotReportedAsBeingOffline() {
        val message = assertNotNull(AIImportException.TimedOut().message)
        assertNotEquals(AIImportException.Offline().message, message)
        assertEquals("OpenAI took too long to answer. Try again, or use Read Text.", message)
        assertFalse(
            "connection" in message.lowercase(),
            "The timeout message must not blame the user's network",
        )
    }

    /**
     * The prompt is what stops the model inventing a hold time nobody
     * prescribed, so its key instruction is worth pinning.
     */
    @Test
    fun thePromptForbidsInventingTimings() {
        assertTrue("Never invent" in OpenAIExerciseInterpreter.SYSTEM_PROMPT)
    }

    // MARK: - The whole request, also covered by the Windows suite

    /** Answers every request with [status] and [body], or throws [failure]. */
    private class StubHttp(
        private val body: String = "",
        private val status: Int = 200,
        private val failure: Exception? = null,
    ) : HttpPosting {
        class Request(val url: String, val headers: Map<String, String>, val body: String)

        val requests = mutableListOf<Request>()

        override suspend fun post(
            url: String, headers: Map<String, String>, body: String,
        ): HttpPosting.Response {
            requests += Request(url, headers, body)
            failure?.let { throw it }
            return HttpPosting.Response(status, this.body)
        }
    }

    /** A Responses reply carrying [payload] as its structured text. */
    private fun envelope(payload: String) = """{"output_text": ${JsonPrimitive(payload)}}"""

    private suspend fun interpret(http: HttpPosting): List<Exercise> =
        OpenAIExerciseInterpreter(apiKey = "sk-test", http = http).interpret("anything")

    @Test
    fun readsExercisesOutOfAStructuredReply() = runTest {
        val exercises = interpret(
            StubHttp(
                envelope(
                    """
                    {"exercises": [
                      {"name": "Chin tucks", "instructions": "Keep level.", "sets": 3, "reps": 10,
                       "holdSeconds": 99999, "restBetweenSetsSeconds": 30},
                      {"name": "   ", "sets": 3, "reps": 10}
                    ]}
                    """,
                ),
            ),
        )

        val exercise = exercises.single()
        assertEquals("Chin tucks", exercise.name)
        assertEquals("Keep level.", exercise.instructions)
        assertEquals(3, exercise.sets)
        assertEquals(10, exercise.reps)
        assertEquals(Exercise.holdRange.last, exercise.holdSeconds, "Normalized on the way out")
        assertEquals(30, exercise.restBetweenSetsSeconds)
    }

    @Test
    fun theRequestNamesTheModelAndAsksForStrictJson() = runTest {
        val http = StubHttp(envelope("""{"exercises": [{"name": "Squats"}]}"""))
        interpret(http)

        val request = http.requests.single()
        assertEquals("https://api.openai.com/v1/responses", request.url)
        assertEquals("Bearer sk-test", request.headers["Authorization"])
        assertEquals("application/json", request.headers["Content-Type"])
        val body = Json.parseToJsonElement(request.body).jsonObject
        assertEquals("gpt-5.6-luna", body.getValue("model").jsonPrimitive.content)
        val format = body.getValue("text").jsonObject.getValue("format").jsonObject
        assertEquals("json_schema", format.getValue("type").jsonPrimitive.content)
        assertEquals(JsonPrimitive(true), format["strict"])
        val messages = body.getValue("input").jsonArray.map { it.jsonObject }
        assertEquals(
            listOf("system", "user"), messages.map { it.getValue("role").jsonPrimitive.content },
        )
        assertEquals("anything", messages[1].getValue("content").jsonPrimitive.content)
    }

    @Test
    fun anEmptyResultIsReportedAsNothingFound() = runTest {
        assertFailsWith<AIImportException.NothingFound> {
            interpret(StubHttp(envelope("""{"exercises": []}""")))
        }
    }

    @Test
    fun statusCodesMapToTheReasonTheyMean() = runTest {
        assertFailsWith<AIImportException.Unauthorized> { interpret(StubHttp("{}", 401)) }
        assertFailsWith<AIImportException.Unauthorized> { interpret(StubHttp("{}", 403)) }
        assertFailsWith<AIImportException.RateLimited> { interpret(StubHttp("{}", 429)) }
        val error = assertFailsWith<AIImportException.Server> { interpret(StubHttp("{}", 500)) }
        assertEquals(500, error.status)
        assertEquals("OpenAI returned an error (500).", error.message)
    }

    @Test
    fun aServerErrorShowsOpenAIsOwnMessage() = runTest {
        val error = assertFailsWith<AIImportException.Server> {
            interpret(StubHttp("""{"error": {"message": "That model is retired."}}""", 400))
        }
        assertEquals("That model is retired.", error.message)
    }

    @Test
    fun aNetworkFailureIsOffline() = runTest {
        assertFailsWith<AIImportException.Offline> {
            interpret(StubHttp(failure = UnknownHostException("no route")))
        }
    }

    @Test
    fun aSlowAnswerIsTimedOutRatherThanOffline() = runTest {
        assertFailsWith<AIImportException.TimedOut> {
            interpret(StubHttp(failure = SocketTimeoutException("timed out")))
        }
    }

    @Test
    fun aReplyThatIsNotJsonIsUnreadableRatherThanACrash() = runTest {
        assertFailsWith<AIImportException.UnreadableResponse> {
            interpret(StubHttp("<html>gateway</html>"))
        }
    }

    @Test
    fun aReplyWithNoStructuredTextIsUnreadable() = runTest {
        assertFailsWith<AIImportException.UnreadableResponse> {
            interpret(StubHttp("""{"output": []}"""))
        }
    }
}

/**
 * The secret store contract, exercised against the in-memory implementation
 * the tests use.
 */
class SecretStoreTests {

    @Test
    fun writeThenReadReturnsTheSecret() {
        val store = InMemorySecretStore()
        store.write("sk-abc", AI_IMPORT_KEY_ACCOUNT)
        assertEquals("sk-abc", store.read(AI_IMPORT_KEY_ACCOUNT))
    }

    @Test
    fun readingAnUnsetAccountReturnsNull() {
        assertNull(InMemorySecretStore().read(AI_IMPORT_KEY_ACCOUNT))
    }

    @Test
    fun writingNullRemovesTheSecret() {
        val store = InMemorySecretStore(mapOf(AI_IMPORT_KEY_ACCOUNT to "sk-abc"))
        store.write(null, AI_IMPORT_KEY_ACCOUNT)
        assertNull(store.read(AI_IMPORT_KEY_ACCOUNT))
    }

    @Test
    fun writingAnEmptyStringRemovesTheSecret() {
        val store = InMemorySecretStore(mapOf(AI_IMPORT_KEY_ACCOUNT to "sk-abc"))
        store.write("", AI_IMPORT_KEY_ACCOUNT)
        assertNull(store.read(AI_IMPORT_KEY_ACCOUNT), "Clearing the field removes the key")
    }

    // MARK: - Presence without retrieval

    @Test
    fun existsFollowsWhetherAKeyIsStored() {
        val store = InMemorySecretStore()
        assertFalse(store.exists(AI_IMPORT_KEY_ACCOUNT))
        store.write("sk-abc", AI_IMPORT_KEY_ACCOUNT)
        assertTrue(store.exists(AI_IMPORT_KEY_ACCOUNT))
        store.write(null, AI_IMPORT_KEY_ACCOUNT)
        assertFalse(store.exists(AI_IMPORT_KEY_ACCOUNT))
    }

    @Test
    fun existsIgnoresOtherAccounts() {
        val store = InMemorySecretStore(mapOf(AI_IMPORT_KEY_ACCOUNT to "sk-abc"))
        assertFalse(store.exists("some-other-account"))
    }

    /**
     * The point of `exists`: a presence check must be answerable without
     * retrieving the secret. On a Mac a retrieval can put a password prompt on
     * screen; on Android it decrypts through the Keystore. The Mac app used to
     * do that on every launch, for a boolean, so the controller, which asks at
     * launch, is held to it here too.
     */
    @Test
    fun aPresenceCheckNeverRetrievesTheSecret() = runTest {
        val store = CountingSecretStore()
        assertTrue(store.exists(AI_IMPORT_KEY_ACCOUNT))
        assertTrue(AIImportController(store, this).state.value.isConfigured)
        assertEquals(0, store.reads, "A read here decrypts the secret for a boolean")
    }

    /** Counts reads so a test can assert none happened. */
    private class CountingSecretStore : SecretStoring {
        var reads = 0
            private set

        override fun read(account: String): String {
            reads += 1
            return "sk-abc"
        }

        override fun exists(account: String): Boolean = true

        override fun write(value: String?, account: String) = Unit
    }
}
