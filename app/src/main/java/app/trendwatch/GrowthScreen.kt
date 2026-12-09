package app.trendwatch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay

@Composable
fun GrowthScreen() {
    val vm: ProfilesVM = viewModel()
    var window by remember { mutableStateOf(GrowthCalc.Window.LAST_CHECK) }
    LaunchedEffect(Unit) { while (true) { vm.reload(); delay(5000) } }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
            Text("Growth", style = MaterialTheme.typography.headlineSmall)
            Text("Best growth per hour between checks (videos under ${GrowthCalc.MIN_VIEWS} views are hidden)",
                style = MaterialTheme.typography.labelSmall)
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(GrowthCalc.Window.values().toList()) { w ->
                FilterChip(window == w, { window = w }, { Text(w.label) })
            }
        }
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Platform.values().forEach { p ->
                val rows = GrowthCalc.rows(vm.snapshots, p, window).take(10)
                item(key = "h-$p") {
                    Text(p.name.lowercase().replaceFirstChar { it.uppercase() },
                        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
                }
                if (rows.isEmpty()) item(key = "e-$p") {
                    Text("Nothing to show yet. Growth appears after a profile has been checked at least twice.",
                        style = MaterialTheme.typography.bodySmall)
                } else items(rows, key = { "${it.profile.id}-${it.video.videoId}" }) { GrowthRowCard(it) }
            }
        }
    }
}

@Composable
private fun GrowthRowCard(r: GrowthCalc.Row) {
    val uri = LocalUriHandler.current
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(r.video.title, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                Text(r.profile.name, style = MaterialTheme.typography.labelSmall)
                val parts = listOfNotNull(
                    "▲ +${fmt(r.gainedViews.toDouble())} views",
                    "${fmt(r.perHour)}/hr",
                    r.gainedLikes?.takeIf { it > 0 }?.let { "+${fmt(it.toDouble())} likes" },
                    r.pct?.let { "+${fmt(it)}%" },
                    r.video.views?.let { "${fmt(it.toDouble())} total" },
                )
                Text(parts.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall)
                Text("over ${"%.1f".format(r.hours)} h", style = MaterialTheme.typography.labelSmall)
            }
            TextButton({ runCatching { uri.openUri(r.video.url) } }) { Text("Open") }
        }
    }
}
