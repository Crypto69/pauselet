package com.pauselet.pauselet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pauselet.core.AIImportController
import com.pauselet.core.Exercise
import com.pauselet.core.ExerciseImporter
import com.pauselet.pauselet.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val PLACEHOLDER =
    "3 sets of 10 chin tucks, hold 5 seconds, rest 30 seconds between sets\nWall slides 3 x 15"

/**
 * Paste a physiotherapist's instructions, see what was understood, fix
 * anything wrong, and add the lot. Nothing is added until the person presses
 * Add, which is what makes an imperfect reading, or an AI's reply, safe.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(ai: AIImportController, onClose: () -> Unit, onAdd: (List<Exercise>) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var drafts by rememberSaveable { mutableStateOf(emptyList<Exercise>()) }
    // Set once the person has asked, so the empty state does not read as a
    // failure before they have typed anything.
    var hasParsed by rememberSaveable { mutableStateOf(false) }
    var isInterpreting by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val aiState by ai.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    fun interpret() {
        focus.clearFocus()
        error = null
        isInterpreting = true
        scope.launch {
            try {
                // On failure what was read locally stays on screen, and the
                // error says what happened.
                drafts = ArrayList(ai.interpret(text))
                hasParsed = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message
            } finally {
                isInterpreting = false
            }
        }
    }

    BackHandler(onBack = onClose)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Import", Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = onClose, modifier = Modifier.testTag("importCancel")) {
                        Glyph(R.drawable.ic_close, description = "Cancel")
                    }
                },
                actions = {
                    TextButton(
                        onClick = { onAdd(drafts) },
                        enabled = drafts.isNotEmpty() && drafts.all { it.isValid },
                        modifier = Modifier.testTag("importAdd"),
                    ) { Text(if (drafts.isEmpty()) "Add" else "Add ${drafts.size}") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Section(
                "Paste",
                footer = "Paste what your physiotherapist wrote. Check the result before adding it.",
            ) {
                OutlinedTextField(
                    text, { text = it },
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag("importText"),
                    label = { Text("Exercise text") },
                    placeholder = { Text(PLACEHOLDER) },
                    minLines = 4, maxLines = 10,
                )
                ActionRow(
                    "Read Text", R.drawable.ic_document_scanner,
                    {
                        focus.clearFocus()
                        error = null
                        hasParsed = true
                        drafts = ArrayList(ExerciseImporter.parse(text))
                    },
                    Modifier.testTag("importReadText"), isEnabled = text.isNotBlank(),
                )
                if (aiState.isConfigured) {
                    ActionRow(
                        if (isInterpreting) "Interpreting…" else "Interpret with AI",
                        R.drawable.ic_auto_awesome, ::interpret,
                        Modifier.testTag("importInterpret"),
                        isEnabled = text.isNotBlank() && !isInterpreting,
                    )
                }
                if (drafts.isNotEmpty()) {
                    ActionRow(
                        "Clear", R.drawable.ic_delete,
                        {
                            drafts = emptyList()
                            hasParsed = false
                            error = null
                        },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                error?.let { Notice(it, R.drawable.ic_warning_fill, Tint.caution) }
            }

            if (drafts.isNotEmpty()) {
                val word = if (drafts.size == 1) "exercise" else "exercises"
                Section(
                    "Found ${drafts.size} $word",
                    footer = "Edit anything that came out wrong, or remove it.",
                ) {
                    drafts.forEachIndexed { index, draft ->
                        key(draft.id) {
                            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                            ExerciseRowEditor(
                                draft,
                                onChange = { changed ->
                                    drafts = drafts.map { if (it.id == changed.id) changed else it }
                                },
                                onRemove = { drafts = drafts.filter { it.id != draft.id } },
                            )
                        }
                    }
                }
            } else if (hasParsed) {
                Notice(
                    "No exercises found in that text. Try including the sets and reps, like " +
                        "\"3 sets of 10\".",
                    R.drawable.ic_help, MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
