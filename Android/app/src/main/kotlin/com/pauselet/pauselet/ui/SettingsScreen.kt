package com.pauselet.pauselet.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pauselet.core.AIImportController
import com.pauselet.core.AIImportModel
import com.pauselet.core.Settings
import com.pauselet.pauselet.AppModel
import com.pauselet.pauselet.R
import com.pauselet.pauselet.coach.SpeechCoach
import com.pauselet.pauselet.delivery.Permissions
import kotlin.math.roundToInt

/** Quiet hours, snooze, sounds, the coach's voice, AI import, permissions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(model: AppModel, speech: SpeechCoach) {
    val state by model.engine.state.collectAsStateWithLifecycle()
    val settings = state.settings
    fun update(change: Settings.() -> Settings) =
        model.change { updateSettings(this.settings.change()) }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Settings", Modifier.semantics { heading() }) }) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            QuietHoursSection(settings, ::update)
            BehaviourSection(settings, ::update)
            VoiceCoachSection(settings, speech, ::update)
            AIImportSection(settings, model.ai, ::update)
            PermissionsSection()
            Section(
                "Data",
                footer = "All reminders and history stay on this device. There is no account and " +
                    "no sync. The only thing that ever leaves is exercise text you explicitly " +
                    "choose to interpret with AI, above. Android's own backup, if you use it, " +
                    "includes your reminders and history but never your OpenAI key.",
            ) {
                InfoRow("Stored at", "Pauselet's private storage")
            }
        }
    }
}

@Composable
private fun InfoRow(title: String, value: String) = Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    Text(
        value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.End,
    )
}

@Composable
private fun QuietHoursSection(settings: Settings, update: (Settings.() -> Settings) -> Unit) {
    val quiet = settings.quietHours
    Section("Quiet Hours") {
        SwitchRow(
            "Enable quiet hours", quiet.isEnabled,
            { update { copy(quietHours = quietHours.copy(isEnabled = it)) } },
            help = "Silences reminders during a window you choose, such as overnight. Fixed-time " +
                "reminders whose moment falls inside the window are skipped; repeating interval " +
                "reminders resume once it ends.",
        )
        if (quiet.isEnabled) {
            TimeRow("From", TimeOfDay.of(quiet.startHour, quiet.startMinute), {
                update {
                    copy(quietHours = quietHours.copy(startHour = it.hour, startMinute = it.minute))
                }
            })
            TimeRow("To", TimeOfDay.of(quiet.endHour, quiet.endMinute), {
                update {
                    copy(quietHours = quietHours.copy(endHour = it.hour, endMinute = it.minute))
                }
            })
            SwitchRow(
                "Still show critical reminders", quiet.allowsCritical,
                { update { copy(quietHours = quietHours.copy(allowsCritical = it)) } },
                help = "Lets Critical reminders through during quiet hours. Keep this on if a " +
                    "reminder matters medically — pressure relief still matters at 3am. Every " +
                    "other tier stays silent.",
            )
        }
    }
}

@Composable
private fun BehaviourSection(settings: Settings, update: (Settings.() -> Settings) -> Unit) =
    Section("Behaviour") {
        StepperRow(
            "Snooze length: ${settings.snoozeMinutes} min", settings.snoozeMinutes, 1..120,
            { update { copy(snoozeMinutes = it) } }, spokenName = "Snooze length",
            help = "How long Snooze puts a reminder off for. A snooze always brings the reminder " +
                "back, even if its next scheduled time is further away.",
        )
        StepperRow(
            "Subtle cards stay for ${settings.subtleDisplaySeconds}s",
            settings.subtleDisplaySeconds, 2..60,
            { update { copy(subtleDisplaySeconds = it) } }, spokenName = "Subtle card time",
            help = "How long a Subtle card stays on screen inside the app before it fades away. " +
                "Individual reminders can override this in their own settings.",
        )
        SwitchRow(
            "Play sounds", settings.soundEnabled, { update { copy(soundEnabled = it) } },
            help = "Plays a sound for Important reminders, and for Critical reminders while " +
                "Pauselet is open. Subtle and Normal reminders are always silent, as is any " +
                "reminder whose sound is set to None. Critical alarms while Pauselet is closed " +
                "always ring, so they can reach you, unless their own sound is None.",
        )
    }

/** The coach's first real cue, for hearing a voice before an exercise does. */
private const val SAMPLE_CUE = "Set 1, rep 1. Hold for 5 seconds."

@Composable
private fun VoiceCoachSection(
    settings: Settings, speech: SpeechCoach, update: (Settings.() -> Settings) -> Unit,
) {
    val spoken by speech.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    if (settings.voiceCoachEnabled) {
        // Again on every return: a voice may have been installed meanwhile.
        LifecycleResumeEffect(Unit) {
            speech.warmUp()
            onPauseOrDispose {}
        }
    }
    Section(
        "Voice Coach",
        footer = if (settings.voiceCoachEnabled) {
            "English voices only, and only ones that work without a connection, so your exercises " +
                "stay on this phone. Cues lower other audio rather than stopping it, and play " +
                "even on Silent. A coached exercise pauses if you leave Pauselet, so a hold never " +
                "finishes in your pocket."
        } else {
            null
        },
    ) {
        SwitchRow(
            "Speak exercise cues", settings.voiceCoachEnabled,
            { update { copy(voiceCoachEnabled = it) } }, Modifier.testTag("voiceCoach"),
            help = "Reads out each set, rep, hold and rest while the exercise takeover coaches " +
                "you through an exercise. Reps without a hold are counted at a steady pace.",
        )
        if (!settings.voiceCoachEnabled) return@Section
        val chosen = settings.voiceCoachVoiceIdentifier
            ?.takeIf { id -> spoken.voices.any { it.id == id } }
        ChoiceRow(
            "Voice", chosen,
            listOf<Pair<String?, String>>(null to "Best available") +
                spoken.voices.map { it.id to it.label },
            { update { copy(voiceCoachVoiceIdentifier = it) } },
        )
        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            Text("Speaking pace", style = MaterialTheme.typography.bodyLarge)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Caption("Slower")
                val pace = remember {
                    SliderState(settings.voiceCoachRate.toFloat().coerceIn(30f, 70f), 7, 30f..70f)
                }
                Slider(
                    pace,
                    onValueChange = {
                        pace.value = it
                        update { copy(voiceCoachRate = (it / 5).roundToInt() * 5) }
                    },
                    modifier = Modifier.weight(1f).semantics {
                        contentDescription = "Speaking pace"
                        stateDescription = "${settings.voiceCoachRate} percent"
                    },
                )
                Caption("Faster")
            }
        }
        ActionRow(
            if (spoken.isSpeaking) "Speaking…" else "Test Voice", R.drawable.ic_volume_up,
            {
                speech.speak(
                    SAMPLE_CUE, settings.voiceCoachVoiceIdentifier, settings.voiceCoachRate,
                )
            },
            Modifier.testTag("voiceCoachTest"), isEnabled = !spoken.isSpeaking,
        )
        ActionRow("Get more voices", R.drawable.ic_settings, {
            val _ = runCatching {
                context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            }
        })
    }
}

/**
 * Entirely optional: with no key stored the importer still works and the app
 * makes no network requests at all. So the copy is explicit about what is sent
 * where: it is the only part of the app that leaves the phone.
 */
@Composable
private fun AIImportSection(
    settings: Settings, ai: AIImportController, update: (Settings.() -> Settings) -> Unit,
) {
    val state by ai.state.collectAsStateWithLifecycle()
    LaunchedEffect(ai) { ai.refresh() }
    // Held here only, never saved: a key must not end up in the system's copy
    // of the screen's state.
    val key = remember { TextFieldState() }
    var storeError by remember { mutableStateOf<String?>(null) }
    fun commit() {
        if (key.text.isBlank()) return
        storeError = ai.store(key.text.toString())
        if (storeError == null) key.clearText()
    }

    Section(
        "Exercise Import",
        footer = "Optional. Pasted exercise text is read on this phone; adding a key lets you " +
            "send it to OpenAI instead, which handles unusual wording better. Only text you " +
            "explicitly choose to interpret is ever sent, and your key is encrypted on this " +
            "device and never backed up.",
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedSecureTextField(
                key, Modifier.weight(1f).testTag("aiKeyField"),
                label = { Text("OpenAI API key") },
                placeholder = { Text("sk-…") },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password, imeAction = ImeAction.Done,
                    autoCorrectEnabled = false,
                ),
                onKeyboardAction = { commit() },
            )
            TextButton(onClick = ::commit, enabled = key.text.isNotBlank()) { Text("Save") }
        }
        if (state.isConfigured) {
            Row(
                Modifier.fillMaxWidth().padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Notice(
                    "A key is stored on this phone", R.drawable.ic_verified_fill,
                    MaterialTheme.colorScheme.onSurfaceVariant, Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        storeError = ai.store(null)
                        key.clearText()
                    },
                ) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            }
            val model = AIImportModel.resolve(settings.aiImportModel)
            ChoiceRow(
                "Model", model, AIImportModel.entries.map { it to it.title },
                { chosen ->
                    ai.model = chosen
                    // No preference is written as none, so a better default
                    // reaches everyone who never chose.
                    update {
                        copy(aiImportModel = chosen.rawValue.takeIf { chosen != AIImportModel.default })
                    }
                },
            )
            Caption(model.detail, Modifier.padding(horizontal = 16.dp))
            ActionRow(
                if (state.isTesting) "Testing…" else "Test Key", R.drawable.ic_check_circle,
                {
                    ai.model = model
                    ai.testKey()
                },
                Modifier.testTag("aiTestKey"), isEnabled = !state.isTesting,
            )
        }
        storeError?.let { Notice(it, R.drawable.ic_warning_fill, Tint.caution) }
        when (val result = state.testResult) {
            AIImportController.TestResult.Success ->
                Notice("The key works.", R.drawable.ic_check_circle_fill, Tint.success)
            is AIImportController.TestResult.Failure ->
                Notice(result.message, R.drawable.ic_cancel_fill, Tint.caution)
            null -> Unit
        }
    }
}

@Composable
private fun PermissionsSection() {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(Permissions.read(context)) }
    // Coming back from the phone's settings: read what the user chose there.
    LifecycleResumeEffect(Unit) {
        allowed = Permissions.read(context)
        onPauseOrDispose {}
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        Permissions.rememberAsked(context)
        allowed = Permissions.read(context)
    }
    fun open(intent: Intent) {
        // Some makers leave a page out; the app's own page always exists.
        val _ = runCatching { context.startActivity(intent) }
            .recoverCatching { context.startActivity(Permissions.appSettings(context)) }
    }
    val hasNotifications = allowed.notifications == Permissions.Notifications.ALLOWED
    val explanations = listOfNotNull(
        "Without notifications, reminders cannot reach you when Pauselet is closed."
            .takeIf { !hasNotifications },
        "Without exact alarms, Android may deliver reminders many minutes late."
            .takeIf { !allowed.exactAlarms },
        ("Without full-screen access, a Critical reminder still rings, but shows as a " +
            "notification instead of taking over the lock screen.").takeIf { !allowed.fullScreen },
        "While its battery use is restricted, Android may hold Pauselet's reminders back."
            .takeIf { !allowed.background },
    )
    Section(
        "Permissions",
        footer = explanations.joinToString(" ").ifEmpty {
            "Some phones also have battery savers of their own that stop apps in the background. " +
                "If reminders arrive late, allow Pauselet to run in the background there."
        },
    ) {
        PermissionRow(
            "Notifications",
            when (allowed.notifications) {
                Permissions.Notifications.ALLOWED -> "Allowed"
                Permissions.Notifications.DENIED -> "Denied"
                Permissions.Notifications.NOT_ASKED -> "Not asked yet"
            },
            hasNotifications,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                Permissions.canAskForNotifications(context)
            ) {
                ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                open(Permissions.notificationSettings(context))
            }
        }
        PermissionRow(
            "Exact alarms", if (allowed.exactAlarms) "Allowed" else "Not allowed",
            allowed.exactAlarms,
        ) { open(Permissions.exactAlarmSettings(context)) }
        PermissionRow(
            "Full-screen alarms", if (allowed.fullScreen) "Allowed" else "Not allowed",
            allowed.fullScreen,
        ) { open(Permissions.fullScreenSettings(context)) }
        PermissionRow(
            "Battery use", if (allowed.background) "Not restricted" else "Restricted",
            allowed.background,
        ) { open(Permissions.appSettings(context)) }
    }
}

@Composable
private fun PermissionRow(title: String, value: String, isFine: Boolean, onClick: () -> Unit) =
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .clickable(onClickLabel = "change", onClick = onClick)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(
            value, style = MaterialTheme.typography.bodyMedium,
            color = if (isFine) MaterialTheme.colorScheme.onSurfaceVariant else Tint.caution,
        )
    }
