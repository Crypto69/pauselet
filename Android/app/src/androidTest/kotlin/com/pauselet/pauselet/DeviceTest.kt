package com.pauselet.pauselet

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.pauselet.core.DefaultReminders
import com.pauselet.core.Reminder
import com.pauselet.core.Settings
import com.pauselet.pauselet.ui.PauseletTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule

/**
 * The real app in the real process, put back to its first launch before every
 * test.
 */
abstract class DeviceTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val context: Context = instrumentation.targetContext
    protected val model: AppModel get() = PauseletApp.model(context)
    private var app: ActivityScenario<MainActivity>? = null

    @Before
    fun startAfresh() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.POST_NOTIFICATIONS,
            )
        }
        onMain { reset(DefaultReminders.starterSet()) }
    }

    @After
    fun close() {
        onMain { reset(emptyList()) }
        app?.close()
    }

    private fun reset(reminders: List<Reminder>) = model.change {
        // A pause takes down whatever is on screen; the new settings lift it.
        setPaused(true)
        updateSettings(Settings())
        this.reminders.toList().forEach { delete(it.id) }
        reminders.forEach { add(it) }
        clearHistory()
    }

    protected fun launch() {
        app = ActivityScenario.launch(MainActivity::class.java)
    }

    /** Puts one piece of the interface on screen in place of the whole app. */
    protected fun show(content: @Composable () -> Unit) {
        app!!.onActivity { it.setContent { PauseletTheme(content = content) } }
    }

    protected fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    protected fun waitForTag(tag: String, timeout: Long = 30_000) =
        compose.waitUntil(timeout) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }

    protected fun waitForText(text: String, timeout: Long = 30_000) =
        compose.waitUntil(timeout) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }

    protected fun tap(tag: String) {
        waitForTag(tag)
        compose.onNodeWithTag(tag).performClick()
    }
}
