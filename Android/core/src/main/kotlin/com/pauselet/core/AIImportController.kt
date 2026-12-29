package com.pauselet.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Owns the API key and the state of any key test in flight, so the settings
 * section and the import screen share one view of whether AI import is
 * available.
 *
 * The key is read from the secret store on demand rather than held in state:
 * nothing in the UI ever needs its value, only whether one exists.
 */
class AIImportController(
    private val secrets: SecretStoring,
    private val scope: CoroutineScope,
    private val makeInterpreter: (String, AIImportModel) -> ExerciseInterpreting =
        { key, model -> OpenAIExerciseInterpreter(key, model) },
) {
    sealed interface TestResult {
        data object Success : TestResult
        data class Failure(val message: String) : TestResult
    }

    data class State(
        /** True when a key is stored, so callers can show or hide the AI path. */
        val isConfigured: Boolean = false,
        val isTesting: Boolean = false,
        /** The result of the last "Test Key", cleared when the key changes. */
        val testResult: TestResult? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** The model chosen in settings. */
    var model: AIImportModel = AIImportModel.default

    init {
        refresh()
    }

    /** Checks only for the key's presence, never its value. */
    fun refresh() {
        val exists = runCatching { secrets.exists(AI_IMPORT_KEY_ACCOUNT) }.getOrDefault(false)
        _state.update { it.copy(isConfigured = exists) }
    }

    /**
     * Stores a key, or removes it when [key] is `null` or blank.
     *
     * @return the error to show, or `null` on success: a store that cannot be
     *   written to is worth telling the user about.
     */
    fun store(key: String?): String? {
        _state.update { it.copy(testResult = null) }
        return try {
            secrets.write(key?.trim(), AI_IMPORT_KEY_ACCOUNT)
            refresh()
            null
        } catch (error: SecretStoreException) {
            error.message
        }
    }

    /** Throws [AIImportException], or [SecretStoreException] when the key is unreadable. */
    suspend fun interpret(text: String): List<Exercise> {
        val key = secrets.read(AI_IMPORT_KEY_ACCOUNT)?.ifEmpty { null }
            ?: throw AIImportException.MissingKey()
        return makeInterpreter(key, model).interpret(text)
    }

    /**
     * Proves the whole path works (key, model, network) on a scrap of text, so
     * a bad key is discovered in Settings rather than mid-import.
     */
    fun testKey() {
        if (_state.value.isTesting) return
        _state.update { it.copy(isTesting = true, testResult = null) }
        scope.launch {
            val result = try {
                interpret(TEST_PHRASE)
                TestResult.Success
            } catch (error: CancellationException) {
                throw error
            } catch (_: AIImportException.NothingFound) {
                // The key and the model worked; the model just found nothing
                // in a deliberately trivial phrase. That is still a pass.
                TestResult.Success
            } catch (error: Exception) {
                TestResult.Failure(error.message ?: "The key could not be tested.")
            }
            _state.update { it.copy(isTesting = false, testResult = result) }
        }
    }

    private companion object {
        const val TEST_PHRASE = "3 sets of 10 squats"
    }
}
