package com.pauselet.pauselet

import android.content.Context
import androidx.core.content.edit
import com.pauselet.core.RatingPrompt
import com.pauselet.core.RatingRecordStoring
import java.time.Instant

/** What has been asked of the store so far. Belongs to this install only. */
class PreferencesRatingStore(context: Context) : RatingRecordStoring {
    private val preferences = context.getSharedPreferences("rating", Context.MODE_PRIVATE)

    override var record: RatingPrompt.Record
        get() = RatingPrompt.Record(
            lastAskedVersion = preferences.getString(KEY_VERSION, null),
            lastAskedAt = preferences.getLong(KEY_AT, 0).takeIf { it > 0 }
                ?.let(Instant::ofEpochSecond),
        )
        set(value) = preferences.edit {
            putString(KEY_VERSION, value.lastAskedVersion)
            putLong(KEY_AT, value.lastAskedAt?.epochSecond ?: 0)
        }

    private companion object {
        const val KEY_VERSION = "lastAskedVersion"
        const val KEY_AT = "lastAskedAt"
    }
}
