package com.pauselet.core

import com.pauselet.core.AIImportController.TestResult
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The key's life in the secret store, and the guarantee that no request is
 * made without one. The OpenAI client and its parsing are covered by
 * [ExerciseInterpreterTests]; nothing here reaches the network.
 */
class AIImportControllerTests {
    private val scope = TestScope()

    private fun answering(vararg exercises: Exercise) =
        ExerciseInterpreting { exercises.toList() }

    private fun failing(error: AIImportException) = ExerciseInterpreting { throw error }

    /** Refuses every write, standing in for a keystore the app cannot reach. */
    private class UnwritableStore : SecretStoring {
        override fun read(account: String): String? = null
        override fun exists(account: String): Boolean = false
        override fun write(value: String?, account: String): Unit =
            throw SecretStoreException("Could not reach the keystore.")
    }

    private fun holding(key: String) = InMemorySecretStore(mapOf(AI_IMPORT_KEY_ACCOUNT to key))

    private fun controller(
        secrets: SecretStoring = InMemorySecretStore(),
        interpreter: ExerciseInterpreting = answering(),
    ) = AIImportController(secrets, scope) { _, _ -> interpreter }

    private val AIImportController.isConfigured: Boolean get() = state.value.isConfigured
    private val AIImportController.testResult: TestResult? get() = state.value.testResult

    // MARK: - The key

    @Test
    fun startsUnconfiguredWithNoStoredKey() {
        assertFalse(controller().isConfigured)
    }

    @Test
    fun storingAKeyConfiguresIt() {
        val ai = controller()

        assertNull(ai.store("sk-test"))

        assertTrue(ai.isConfigured)
    }

    @Test
    fun storedKeyIsTrimmed() {
        val secrets = InMemorySecretStore()
        val ai = controller(secrets)

        ai.store("  sk-test\n")

        assertEquals("sk-test", secrets.read(AI_IMPORT_KEY_ACCOUNT))
    }

    @Test
    fun storingNullRemovesTheKey() {
        val ai = controller(holding("sk-test"))
        assertTrue(ai.isConfigured)

        ai.store(null)

        assertFalse(ai.isConfigured)
    }

    @Test
    fun aBlankKeyCountsAsNoKey() {
        val ai = controller()

        ai.store("   ")

        assertFalse(ai.isConfigured)
    }

    /**
     * A store that cannot be written to is worth saying out loud rather than
     * silently losing what the user typed.
     */
    @Test
    fun anUnwritableStoreReturnsAnError() {
        val ai = controller(UnwritableStore())

        val error = ai.store("sk-test")

        assertNotNull(error)
        assertFalse(ai.isConfigured)
    }

    @Test
    fun storingAKeyClearsTheLastTestResult() = scope.runTest {
        val ai = controller(holding("sk-old"), failing(AIImportException.Unauthorized()))
        ai.testKey()
        settle(ai)
        assertIs<TestResult.Failure>(ai.testResult, "There has to be a stale result to clear")

        ai.store("sk-test")

        assertNull(ai.testResult)
    }

    // MARK: - Interpreting

    @Test
    fun interpretingWithoutAKeyThrowsRatherThanCallingOut() = scope.runTest {
        val ai = controller(interpreter = answering(Exercise(name = "Should not happen")))

        assertFailsWith<AIImportException.MissingKey> { ai.interpret("3 sets of 10 squats") }
    }

    @Test
    fun interpretingWithAKeyReturnsTheInterpretedExercises() = scope.runTest {
        val ai = controller(
            holding("sk-test"), answering(Exercise(name = "Squats", sets = 3, reps = 10)),
        )

        val exercises = ai.interpret("3 sets of 10 squats")

        assertEquals(listOf("Squats"), exercises.map { it.name })
    }

    // MARK: - Testing the key

    @Test
    fun testKeySucceedsWhenTheInterpreterAnswers() = scope.runTest {
        val ai = controller(holding("sk-test"), answering(Exercise(name = "Squats")))

        ai.testKey()
        settle(ai)

        assertEquals(TestResult.Success, ai.testResult)
    }

    /**
     * The key and the model worked; the model just found nothing in a
     * deliberately trivial phrase. That is still a pass.
     */
    @Test
    fun nothingFoundStillCountsAsAWorkingKey() = scope.runTest {
        val ai = controller(holding("sk-test"), failing(AIImportException.NothingFound()))

        ai.testKey()
        settle(ai)

        assertEquals(TestResult.Success, ai.testResult)
    }

    @Test
    fun aBadKeyReportsTheFailure() = scope.runTest {
        val ai = controller(holding("sk-bad"), failing(AIImportException.Unauthorized()))

        ai.testKey()
        settle(ai)

        val failure = assertIs<TestResult.Failure>(ai.testResult)
        assertEquals("That API key was rejected. Check it in Settings.", failure.message)
    }

    // MARK: - Also covered by the Windows suite

    @Test
    fun startsConfiguredWhenAKeyIsAlreadyStored() {
        assertTrue(controller(holding("sk-existing")).isConfigured)
    }

    @Test
    fun interpretingPassesTheStoredKeyAndChosenModel() = scope.runTest {
        val used = mutableListOf<Pair<String, AIImportModel>>()
        val ai = AIImportController(holding("sk-test"), scope) { key, model ->
            used += key to model
            answering(Exercise(name = "Chin tucks"))
        }
        ai.model = AIImportModel.MINI

        ai.interpret("Chin tucks 3 x 10, hold 5 seconds")

        assertEquals(listOf("sk-test" to AIImportModel.MINI), used)
    }

    /**
     * `testKey` runs its work in the controller's scope; let that run dry
     * rather than waiting for a fixed time.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun settle(ai: AIImportController) {
        assertTrue(ai.state.value.isTesting, "testKey never started")
        scope.advanceUntilIdle()
        assertFalse(ai.state.value.isTesting, "testKey never finished")
    }
}
