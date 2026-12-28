package com.pauselet.pauselet.delivery

import android.content.Context
import com.pauselet.core.FileDataStore
import com.pauselet.core.ReminderEngine
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * The little that can be read before the first unlock: when the next Critical
 * alarms are due, and which of them have already rung.
 */
class BootStore(context: Context) {
    private val directory = context.createDeviceProtectedStorageContext().filesDir
    private val snapshotFile = File(directory, "next-alarms")
    private val deliveredFile = File(directory, "rung-before-unlock")

    var snapshot: BootSnapshot
        get() = BootSnapshot.decode(read(snapshotFile))
        set(value) {
            val text = value.encode()
            if (text == read(snapshotFile)) return
            // Losing it costs a ring after a restart; it must not cost a crash.
            val _ = runCatching {
                FileDataStore.writeAtomically(snapshotFile, text.toByteArray())
            }
        }

    /** When the last ring before the unlock was, so the next check starts there. */
    val lastDelivery: Instant? get() = delivered().maxOfOrNull { it.deliveredAt }

    fun recordDelivery(fires: List<BootSnapshot.Fire>, at: Instant) {
        val lines = fires.joinToString("") {
            "${it.reminderId}|${it.stampDate.epochSecond}|${at.epochSecond}\n"
        }
        val _ = runCatching { deliveredFile.appendText(lines) }
    }

    fun takeDeliveries(): List<ReminderEngine.ExternalFire> = delivered().also {
        if (deliveredFile.exists()) deliveredFile.delete()
    }

    private fun delivered(): List<ReminderEngine.ExternalFire> =
        read(deliveredFile).lineSequence().mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size != 3) return@mapNotNull null
            runCatching {
                ReminderEngine.ExternalFire(
                    reminderId = UUID.fromString(parts[0]),
                    stampDate = Instant.ofEpochSecond(parts[1].toLong()),
                    deliveredAt = Instant.ofEpochSecond(parts[2].toLong()),
                )
            }.getOrNull()
        }.toList()

    private fun read(file: File): String = runCatching { file.readText() }.getOrDefault("")
}
