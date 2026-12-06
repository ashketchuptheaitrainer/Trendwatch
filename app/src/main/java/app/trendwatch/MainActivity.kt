package app.trendwatch

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

class FeedVM(app: Application) : AndroidViewModel(app) {
    var feed by mutableStateOf<Feed?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    init { load() }

    fun load() = viewModelScope.launch {
        loading = true; error = null
        if (feed == null) feed = FeedRepo.cached(getApplication())   // show cache instantly
        try { feed = FeedRepo.fetch(getApplication()) }
        catch (e: Exception) { error = "Couldn't refresh: ${e.message}" }
        loading = false
    }
}

class MainActivity : ComponentActivity() {
    private val vm: FeedVM by viewModels()
    private val askNotif = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
        RefreshWorker.schedule(this)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { App(vm) } } }
    }
}

private val TABS = listOf("all", "stories", "products", "videos", "topics")
private val SORTS = listOf("Heat", "Velocity", "Growth", "Newest")

fun fmt(n: Double): String = when {
    n >= 1e6 -> "%.1fM".format(n / 1e6)
    n >= 1e3 -> "%.1fK".format(n / 1e3)
    n == n.toLong().toDouble() -> n.toLong().toString()
    else -> "%.1f".format(n)
}

@Composable
fun App(vm: FeedVM) {
    var tab by remember { mutableStateOf("all") }
    var source by remember { mutableStateOf<String?>(null) }
    var sort by remember { mutableStateOf("Heat") }
    var query by remember { mutableStateOf("") }
    var showStatus by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }

    val all = vm.feed?.items.orEmpty()
    val inTab = all.filter { tab == "all" || it.category == tab }
    val sources = inTab.map { it.source }.distinct().sorted()
    val shown = inTab
        .filter { source == null || it.source == source }
        .filter { query.isBlank() || it.title.contains(query, ignoreCase = true) }
        .let { list ->
            when (sort) {
                "Velocity" -> list.sortedByDescending { it.velocity ?: -1.0 }
                "Growth" -> list.sortedByDescending { it.deltaPct ?: -1e9 }
                "Newest" -> list.sortedByDescending { it.published ?: "" }
                else -> list.sortedByDescending { it.heat }
            }
        }

    if (showSettings) SettingsDialog(onDismiss = { showSettings = false }, onSaved = { vm.load() })

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("TrendWatch", style = MaterialTheme.typography.headlineSmall)
                Text("Updated ${vm.feed?.generatedAt ?: "never"}", style = MaterialTheme.typography.labelSmall)
            }
            TextButton({ showStatus = !showStatus }) { Text("Sources") }
            TextButton({ showSettings = true }) { Text("Settings") }
            TextButton({ vm.load() }, enabled = !vm.loading) { Text(if (vm.loading) "…" else "Refresh") }
        }
        if (showStatus) Column(Modifier.padding(horizontal = 16.dp)) {
            vm.feed?.sources?.forEach { (k, v) -> Text("$k: $v", style = MaterialTheme.typography.bodySmall) }
        }
        vm.error?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }

        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("Search titles") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        )
        ScrollableTabRow(selectedTabIndex = TABS.indexOf(tab), edgePadding = 8.dp) {
            TABS.forEach { t ->
                Tab(selected = tab == t, onClick = { tab = t; source = null },
                    text = { Text(t.replaceFirstChar { it.uppercase() }) })
            }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(SORTS) { s -> FilterChip(sort == s, { sort = s }, { Text("↓ $s") }) }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { FilterChip(source == null, { source = null }, { Text("All sources") }) }
            items(sources) { s -> FilterChip(source == s, { source = if (source == s) null else s }, { Text(s) }) }
        }
        if (shown.isEmpty() && !vm.loading) {
            Text("Nothing here yet. If this is a fresh install, wait for the first data collection to finish, " +
                "then tap Refresh. Otherwise check the feed URL in Settings.", Modifier.padding(16.dp))
        }
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(shown, key = { it.id }) { ItemCard(it) }
        }
    }
}

@Composable
fun SettingsDialog(onDismiss: () -> Unit, onSaved: () -> Unit) {
    val c = LocalContext.current
    var url by remember { mutableStateOf(Prefs.feedUrl(c)) }
    var notify by remember { mutableStateOf(Prefs.notify(c)) }
    var threshold by remember { mutableStateOf(fmt(Prefs.threshold(c))) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(url, { url = it }, label = { Text("Feed URL") })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Spike notifications", Modifier.weight(1f))
                    Switch(notify, { notify = it })
                }
                OutlinedTextField(threshold, { threshold = it }, singleLine = true,
                    label = { Text("Alert when growth ≥ (%)") })
            }
        },
        confirmButton = {
            TextButton({
                Prefs.setFeedUrl(c, url)
                Prefs.setNotify(c, notify)
                threshold.toDoubleOrNull()?.let { Prefs.setThreshold(c, it) }
                onSaved(); onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun Spark(values: List<Double>, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val mn = values.min()
        val range = (values.max() - mn).takeIf { it > 0 } ?: 1.0
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = size.width * i / (values.size - 1)
            val y = size.height * (1f - ((v - mn) / range).toFloat())
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = 4f))
    }
}

@Composable
fun ItemCard(item: Item) {
    val uri = LocalUriHandler.current
    Card(Modifier.fillMaxWidth().clickable { runCatching { uri.openUri(item.url) } }) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (item.thumb != null) AsyncImage(
                model = item.thumb, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(80.dp).clip(RoundedCornerShape(8.dp)),
            )
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text("${item.source} · heat ${item.heat}" + if (item.isNew) " · NEW" else "",
                    style = MaterialTheme.typography.labelMedium)
                if (item.metrics.isNotEmpty()) Text(
                    item.metrics.entries.joinToString("  ·  ") { "${it.key} ${fmt(it.value)}" },
                    style = MaterialTheme.typography.bodySmall)
                val extra = listOfNotNull(
                    item.velocity?.let { "▲ ${fmt(it)} ${item.velocityUnit ?: ""}" },
                    item.deltaPct?.let { "${if (it >= 0) "+" else ""}${fmt(it)}% since last update" },
                )
                if (extra.isNotEmpty()) Text(extra.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall)
                if (item.history.size >= 2) Spark(item.history, Modifier.fillMaxWidth().height(28.dp).padding(top = 6.dp))
            }
        }
    }
}
