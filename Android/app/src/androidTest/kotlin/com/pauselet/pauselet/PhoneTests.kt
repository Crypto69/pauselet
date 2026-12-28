package com.pauselet.pauselet

import androidx.test.platform.app.InstrumentationRegistry
import com.pauselet.core.EditorCatalog
import com.pauselet.pauselet.delivery.BootSnapshot
import com.pauselet.pauselet.delivery.BootStore
import com.pauselet.pauselet.delivery.Notifier
import com.pauselet.pauselet.delivery.Sounds
import com.pauselet.pauselet.ui.SymbolMap
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** The parts that only mean something on Android itself. */
class PhoneTests {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aStoredKeyIsReadBackAndNeverWrittenInTheClear() {
        val store = KeystoreSecretStore(context)
        val account = "test-account"
        try {
            store.write("sk-test-value", account)
            assertEquals("sk-test-value", KeystoreSecretStore(context).read(account))
            val saved = context.getSharedPreferences("secrets", 0).getString(account, null)
            assertFalse("sk-test-value" in assertNotNull(saved))
        } finally {
            store.write(null, account)
        }
        assertFalse(store.exists(account))
        assertNull(store.read(account))
    }

    @Test
    fun everySoundIsInTheApp() {
        for (name in Sounds.available + Sounds.COUNTDOWN_COMPLETE) {
            val uri = Notifier.bundledSound(context, name)
            context.contentResolver.openAssetFileDescriptor(uri, "r").use {
                assertTrue(assertNotNull(it).length > 0, name)
            }
        }
    }

    @Test
    fun everyIconDraws() {
        for (name in SymbolMap.names + EditorCatalog.symbols) {
            assertNotNull(context.getDrawable(SymbolMap.drawable(name)), name)
        }
    }

    @Test
    fun changesReachTheFileInPrivateStorage() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            PauseletApp.model(context).change { clearHistory() }
        }
        assertTrue(File(context.filesDir, "data.json").length() > 0)
    }

    @Test
    fun ringsBeforeTheUnlockAreHandedOverOnce() {
        val store = BootStore(context)
        store.takeDeliveries()
        val at = Instant.ofEpochSecond(1_800_000_000)
        val fire = BootSnapshot.Fire(UUID.randomUUID(), at, at, "Glass")
        store.recordDelivery(listOf(fire), at)
        assertEquals(at, store.lastDelivery)
        assertEquals(listOf(fire.reminderId), store.takeDeliveries().map { it.reminderId })
        assertEquals(emptyList(), store.takeDeliveries())
    }
}
