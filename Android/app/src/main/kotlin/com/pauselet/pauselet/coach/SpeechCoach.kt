package com.pauselet.pauselet.coach

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The one speech synthesizer in the app, so the Settings test button uses the
 * same voice path the coach does.
 *
 * Cues are heard over music and podcasts, and whatever the ringer says:
 * someone mid-exercise is listening for the next rep, not watching the screen.
 * Other audio is lowered for the length of a cue rather than stopped.
 */
class SpeechCoach(private val context: Context) : SpeechCoaching {
    data class State(
        /** True while something is being said; the test button shows it. */
        val isSpeaking: Boolean = false,
        val voices: List<VoiceCatalog.Voice> = emptyList(),
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /**
     * The stored preference, resolved on every utterance, so a voice the user
     * later removes degrades to the best available one rather than to silence.
     */
    var voiceIdentifier: String? = null

    /** `Settings.voiceCoachRate`: percent of normal, with 50 as normal. */
    var rate: Int = 45

    private class Utterance(
        val id: String, val text: String, val voice: String?, val rate: Int,
        val onFinish: (() -> Unit)?,
    ) {
        /** Whether the engine has already been started afresh to say this. */
        var isRetry = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var isReady = false

    /** The line being said, or waiting for the engine to start up. */
    private var current: Utterance? = null
    private var count = 0

    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener {}
            .build()

    /** Starts the engine if need be, so that [State.voices] fills in. */
    fun warmUp() {
        if (engine != null) {
            if (!isReady || readVoices()) return
            forgetEngine()
        }
        engine = TextToSpeech(context) { status -> main.post { started(status) } }
    }

    private fun started(status: Int) {
        val engine = engine ?: return
        if (status != TextToSpeech.SUCCESS) {
            // No speech engine. Forget it, so that one installed later is found.
            forgetEngine()
            _state.value = _state.value.copy(voices = emptyList())
            current?.let { finished(it.id) }
            return
        }
        isReady = true
        engine.setAudioAttributes(attributes)
        engine.setOnUtteranceProgressListener(progress)
        readVoices()
        current?.let(::say)
    }

    /**
     * The connection to the engine ends when the engine is updated, and
     * `TextToSpeech` does not mend it.
     */
    private fun forgetEngine() {
        engine?.shutdown()
        engine = null
        isReady = false
    }

    /** @return false if the engine no longer answers. */
    private fun readVoices(): Boolean {
        // Some engines throw here rather than return nothing.
        val answer = runCatching { engine?.voices }.getOrNull()
        val installed = answer.orEmpty().map {
            VoiceCatalog.Installed(
                id = it.name, locale = it.locale, quality = it.quality,
                needsNetwork = it.isNetworkConnectionRequired,
                isDownloaded =
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty(),
            )
        }
        val voices = VoiceCatalog.offered(installed, homeRegion = Locale.getDefault().country)
        _state.value = _state.value.copy(voices = voices)
        return answer != null
    }

    override fun speak(text: String, onFinish: (() -> Unit)?) =
        speak(text, voiceIdentifier, rate, onFinish)

    /**
     * Speaks with a specific voice and pace: the test button, previewing the
     * current choice.
     */
    fun speak(text: String, voice: String?, rate: Int, onFinish: (() -> Unit)? = null) {
        stop()
        count += 1
        val utterance = Utterance("cue-$count", text, voice, rate, onFinish)
        current = utterance
        _state.value = _state.value.copy(isSpeaking = true)
        if (isReady) say(utterance) else warmUp()
        // An engine that ends in the middle of a line never says so.
        main.postDelayed({
            if (current === utterance) {
                forgetEngine()
                finished(utterance.id)
            }
        }, LINE_LIMIT_MILLIS)
    }

    private fun say(utterance: Utterance) {
        val engine = engine ?: return
        // An engine that has only just started may not have listed any yet.
        if (_state.value.voices.isEmpty()) readVoices()
        val chosen = VoiceCatalog.resolve(utterance.voice, _state.value.voices)
        val voices = runCatching { engine.voices }.getOrNull() ?: return lost(utterance)
        val voice = voices.firstOrNull { it.name == chosen?.id }
        if (voice == null) {
            // Nothing suitable is installed. Say nothing rather than let the
            // engine reach for a voice on a server.
            main.post { finished(utterance.id) }
            return
        }
        engine.voice = voice
        engine.setSpeechRate(VoiceCatalog.speechRate(utterance.rate))
        audio.requestAudioFocus(focus)
        val result = engine.speak(
            utterance.text, TextToSpeech.QUEUE_FLUSH, null, utterance.id,
        )
        if (result != TextToSpeech.SUCCESS) lost(utterance)
    }

    /** The engine did not take the line: start it afresh and try once more. */
    private fun lost(utterance: Utterance) {
        if (utterance.isRetry) {
            main.post { finished(utterance.id) }
            return
        }
        utterance.isRetry = true
        forgetEngine()
        warmUp()
    }

    override fun stop() {
        if (current == null) return
        current = null
        engine?.stop()
        audio.abandonAudioFocusRequest(focus)
        _state.value = _state.value.copy(isSpeaking = false)
    }

    /**
     * Said, or impossible to say: either way whoever is waiting goes on. Ignored
     * for a line that has since been cut off.
     */
    private fun finished(id: String) {
        val utterance = current?.takeIf { it.id == id } ?: return
        current = null
        audio.abandonAudioFocusRequest(focus)
        _state.value = _state.value.copy(isSpeaking = false)
        utterance.onFinish?.invoke()
    }

    /** Called on the engine's own thread. */
    private val progress = object : UtteranceProgressListener() {
        override fun onStart(id: String) = Unit

        override fun onDone(id: String) {
            main.post { finished(id) }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(id: String) {
            main.post { finished(id) }
        }

        override fun onError(id: String, errorCode: Int) {
            main.post { finished(id) }
        }
    }

    private companion object {
        /** Far longer than any cue takes, even at the slowest pace. */
        const val LINE_LIMIT_MILLIS = 20_000L
    }
}
