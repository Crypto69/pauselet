package com.pauselet.pauselet.ui

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.pauselet.core.AboutContent
import com.pauselet.pauselet.BuildConfig
import com.pauselet.pauselet.R

/** What the app is, who made it, and where to find more. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AboutScreen() {
    val context = LocalContext.current
    fun open(url: String, action: String = Intent.ACTION_VIEW) {
        // A phone without a browser or a mail app simply does nothing.
        val _ = runCatching { context.startActivity(Intent(action, url.toUri())) }
    }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val body = MaterialTheme.typography.bodyMedium

    Scaffold(
        topBar = { TopAppBar(title = { Text("About", Modifier.semantics { heading() }) }) },
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier.widthIn(max = contentWidth).fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Header()
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text(AboutContent.ORIGIN, style = body, color = quiet)
                Text(LOCAL_DATA, style = body, color = quiet)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text(
                    AboutContent.MORE_HEADING, Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(AboutContent.NONPROFIT, style = body, color = quiet)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (link in AboutContent.links) {
                        OutlinedButton(onClick = { open(link.url) }) {
                            Symbol(link.symbol, Modifier.padding(end = 8.dp).size(18.dp))
                            Text(link.label)
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                FlowRow(verticalArrangement = Arrangement.Center) {
                    Text(
                        AboutContent.FEEDBACK_PROMPT,
                        Modifier.align(Alignment.CenterVertically), style = body, color = quiet,
                    )
                    TextButton(
                        onClick = { open("mailto:${AboutContent.EMAIL}", Intent.ACTION_SENDTO) },
                    ) { Text(AboutContent.EMAIL) }
                }
                Caption(AboutContent.LICENCE)
            }
        }
    }
}

private const val LOCAL_DATA =
    "Everything is stored locally. There is no account and no sync. The only thing that ever " +
        "leaves this device is exercise text you choose to interpret with your own OpenAI key. " +
        "Critical reminders ring as Android alarms, so they can reach you even in Silent mode."

@Composable
private fun Header() = Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp),
) {
    // The launcher icon's own layers, cropped as a launcher crops them.
    Box(
        Modifier.size(72.dp).clip(MaterialTheme.shapes.large)
            .background(colorResource(R.color.ic_launcher_background)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(R.mipmap.ic_launcher_foreground), null, Modifier.requiredSize(104.dp),
        )
    }
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            "Pauselet", style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Caption("Version ${BuildConfig.VERSION_NAME}")
        Caption("Recurring reminders where you choose how loudly each one interrupts you.")
    }
}
