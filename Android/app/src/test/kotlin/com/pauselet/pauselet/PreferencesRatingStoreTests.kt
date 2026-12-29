package com.pauselet.pauselet

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.pauselet.core.RatingPrompt
import java.time.Instant
import kotlin.test.assertEquals
import org.junit.Test

/** What has been asked of the store has to outlast the app being closed. */
class PreferencesRatingStoreTests {
    private val context = FakeContext()
    private val asked = RatingPrompt.Record("1.4.1", Instant.ofEpochSecond(1_800_000_000))

    /** A new store each time, as after a restart. */
    private fun reopened() = PreferencesRatingStore(context)

    @Test
    fun `a new install has asked nothing`() =
        assertEquals(RatingPrompt.Record(), reopened().record)

    @Test
    fun `a record survives a restart`() {
        reopened().record = asked

        assertEquals(asked, reopened().record)
    }

    @Test
    fun `a record can be cleared`() {
        reopened().record = asked
        reopened().record = RatingPrompt.Record()

        assertEquals(RatingPrompt.Record(), reopened().record)
    }

    private class FakeContext : ContextWrapper(null) {
        private val files = mutableMapOf<String, FakePreferences>()

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            check(mode == Context.MODE_PRIVATE)
            return files.getOrPut(name, ::FakePreferences)
        }
    }

    /** In memory, and only what the store uses. */
    private class FakePreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any?>()

        override fun getAll(): Map<String, *> = values
        override fun contains(key: String) = key in values
        override fun getString(key: String, default: String?) = values[key] as String? ?: default
        override fun getLong(key: String, default: Long) = values[key] as Long? ?: default
        override fun getInt(key: String, default: Int) = unused()
        override fun getFloat(key: String, default: Float) = unused()
        override fun getBoolean(key: String, default: Boolean) = unused()
        override fun getStringSet(key: String, default: Set<String>?) = unused()
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) = unused()
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) = unused()

        override fun edit() = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()

            override fun putString(key: String, value: String?) = put(key, value)
            override fun putLong(key: String, value: Long) = put(key, value)
            override fun putInt(key: String, value: Int) = unused()
            override fun putFloat(key: String, value: Float) = unused()
            override fun putBoolean(key: String, value: Boolean) = unused()
            override fun putStringSet(key: String, value: Set<String>?) = unused()
            override fun remove(key: String) = unused()
            override fun clear() = unused()
            override fun commit() = unused()
            override fun apply() = values.putAll(pending)

            private fun put(key: String, value: Any?) = apply { pending[key] = value }
        }

        private fun unused(): Nothing = error("PreferencesRatingStore does not use this")
    }
}
