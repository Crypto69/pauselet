package com.pauselet.pauselet

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.pauselet.pauselet.delivery.Intents
import com.pauselet.pauselet.ui.PauseletTheme
import com.pauselet.pauselet.ui.TakeoverScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Shows the model's takeover, over the lock screen if need be, and closes when
 * there is none. Everything about the takeover itself lives in the model, so
 * this can come and go.
 */
class TakeoverActivity : ComponentActivity() {
    private val model by lazy { PauseletApp.model(this) }

    /** Home, or another app chosen by hand, rather than something covering us. */
    private var isLeavingByHand = false

    /**
     * Whether the screen has been on while this was showing. Android 8 starts
     * an alarm's screen, stops it while the display is still waking, and
     * starts it again; that is not someone pressing the power button.
     */
    private var wasAwake = false
    private val isAwake get() = getSystemService(PowerManager::class.java).isInteractive

    /**
     * Whether the model counts this screen as showing. It stops doing so the
     * moment this one starts to close, not when Android gets round to stopping
     * it: by then the next takeover may be up, in a screen of its own.
     */
    private var isShown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(SystemBarStyle.dark(clear), SystemBarStyle.dark(clear))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        // A screen restored later must not ask about a reminder long answered.
        if (savedInstanceState == null) handle(intent)
        if (model.surfaces.value.takeover == null) {
            finishAndRemoveTask()
            return
        }
        setContent { PauseletTheme(isDark = true) { Content() } }
        lifecycleScope.launch {
            model.surfaces.collect { if (it.takeover == null) close() }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    wasAwake = wasAwake || isAwake
                    model.surfaces.value.takeover?.tick()
                    delay(TICK_MILLIS)
                }
            }
        }
    }

    private fun close() {
        disappear()
        finishAndRemoveTask()
    }

    private fun disappear() {
        if (!isShown) return
        isShown = false
        model.screenDisappeared(AppModel.Screen.TAKEOVER)
    }

    @Composable
    private fun Content() {
        val surfaces by model.surfaces.collectAsStateWithLifecycle()
        val session = surfaces.takeover ?: return
        val isRinging = session.reminder.id in surfaces.ringing
        val remaining by session.remaining.collectAsStateWithLifecycle()
        val coach by session.coach.state.collectAsStateWithLifecycle()
        // The countdown and the coach are there to be watched. Once they are
        // done, an unanswered takeover lets the phone sleep.
        val staysOn = isRinging || remaining > 0 || coach.session?.isLive == true
        DisposableEffect(staysOn) {
            if (staysOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
        key(session.id) {
            LaunchedEffect(Unit) { title = session.reminder.title }
            TakeoverScreen(
                session, isRinging,
                onSilence = model::silenceTakeover,
                onAnswer = { model.answerTakeover(session, it) },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        // The model's own request to be shown names no reminder.
        val id = Intents.reminderId(intent) ?: return
        model.takeoverOpened(id, byPerson = Intents.openedByPerson(intent))
    }

    override fun onStart() {
        super.onStart()
        isLeavingByHand = false
        wasAwake = false
        if (!isFinishing && model.surfaces.value.takeover != null) {
            isShown = true
            model.screenAppeared(AppModel.Screen.TAKEOVER)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        isLeavingByHand = true
    }

    override fun onStop() {
        if (isShown && !isChangingConfigurations) {
            // The power button counts as leaving by hand as well.
            model.takeoverLeft(byPerson = isLeavingByHand || (wasAwake && !isAwake))
        }
        disappear()
        super.onStop()
    }

    // Any touch or key means somebody is here, so the ringing has done its job.

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) model.silenceTakeover()
        return super.dispatchTouchEvent(event)
    }

    // Public in Activity; only the library in between marks it as its own.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val isRinging = model.surfaces.value.let { it.takeover?.reminder?.id in it.ringing }
        if (event.action == KeyEvent.ACTION_DOWN && isRinging) {
            model.silenceTakeover()
            // The volume key was pressed to stop the noise, not to change it.
            if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
            ) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private companion object {
        const val TICK_MILLIS = 200L
    }
}
