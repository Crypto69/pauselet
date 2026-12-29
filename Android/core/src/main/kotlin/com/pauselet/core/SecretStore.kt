package com.pauselet.core

/**
 * Where a secret is kept. Implemented over the Android Keystore in the app;
 * tests use the in-memory one.
 */
interface SecretStoring {
    /** The stored secret for [account], or `null` when none is stored. */
    fun read(account: String): String?

    /**
     * Whether a secret is stored for [account], without retrieving it, so
     * anything that only wants the boolean never decrypts the secret.
     */
    fun exists(account: String): Boolean

    /** Stores [value], replacing any existing secret. `null` or empty removes it. */
    fun write(value: String?, account: String)
}

/** The account name the exercise importer's API key is stored under. */
const val AI_IMPORT_KEY_ACCOUNT = "openai-api-key"

/** The secret could not be read or written. The message is shown to the user. */
class SecretStoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A secret store that keeps nothing past the process, for tests. */
class InMemorySecretStore(initial: Map<String, String> = emptyMap()) : SecretStoring {
    private val storage = initial.toMutableMap()

    override fun read(account: String): String? = storage[account]

    override fun exists(account: String): Boolean = !storage[account].isNullOrEmpty()

    override fun write(value: String?, account: String) {
        if (value.isNullOrEmpty()) storage.remove(account) else storage[account] = value
    }
}
