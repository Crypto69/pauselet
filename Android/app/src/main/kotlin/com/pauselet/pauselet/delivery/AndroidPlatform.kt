package com.pauselet.pauselet.delivery

import android.content.Context
import android.os.PowerManager
import androidx.core.content.edit
import com.pauselet.core.ReminderEngine
import java.time.Instant
import java.util.UUID

/** The real [Platform]. */
class AndroidPlatform(private val context: Context) : Platform {
    private val notifier = Notifier(context)
    private val alarms = Alarms(context)
    private val sounds = SoundPlayer(context)
    private val bootStore = BootStore(context)
    private val memory = context.getSharedPreferences("delivery", Context.MODE_PRIVATE)

    override val isDisplayOn: Boolean
        get() = context.getSystemService(PowerManager::class.java).isInteractive

    override fun post(note: Note) = notifier.post(note)

    override fun cancel(tag: String) = notifier.cancel(tag)

    override fun shown(): List<ShownNote> = notifier.shown()

    override fun arm(plan: WakePlan) = alarms.arm(plan)

    override fun armRingLimit(reminderId: UUID, at: Instant?) = alarms.armRingLimit(reminderId, at)

    override fun openTakeover() = context.startActivity(Intents.takeoverScreen(context))

    override fun play(sound: String, route: SoundRoute) = sounds.play(sound, route)

    override fun saveBootSnapshot(snapshot: BootSnapshot) {
        bootStore.snapshot = snapshot
    }

    override fun takeBootDeliveries(): List<ReminderEngine.ExternalFire> =
        bootStore.takeDeliveries()

    override var shownWarnings: Map<UUID, Instant>
        get() = memory.getStringSet(KEY_WARNINGS, emptySet()).orEmpty().mapNotNull { entry ->
            val (id, moment) = entry.split("|").takeIf { it.size == 2 } ?: return@mapNotNull null
            runCatching { UUID.fromString(id) to Instant.ofEpochSecond(moment.toLong()) }
                .getOrNull()
        }.toMap()
        set(value) {
            // A takeover that is long past can never be warned about again.
            val cutoff = Instant.now().minusSeconds(24 * 60 * 60)
            val entries = value.filterValues { it > cutoff }
                .mapTo(mutableSetOf()) { (id, at) -> "$id|${at.epochSecond}" }
            memory.edit { putStringSet(KEY_WARNINGS, entries) }
        }

    private companion object {
        const val KEY_WARNINGS = "shownWarnings"
    }
}
