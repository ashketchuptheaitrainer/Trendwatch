package app.trendwatch

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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

    // Daily digest (the "Today" screen)
    var digest by mutableStateOf<Feed?>(null)
    var digestRaw by mutableStateOf<String?>(null)
    var digestDates by mutableStateOf<List<String>>(emptyList())
    var digestDay by mutableStateOf<String?>(null)      // null = today's running digest
    var digestLoading by mutableStateOf(false)
    var digestError by mutableStateOf<String?>(null)

    // Bumped whenever the save folder changes, so the UI re-reads it from Prefs.
    var folderVersion by mutableStateOf(0)

    init { load() }

    fun loadDigest(day: String? = digestDay) = viewModelScope.launch {
        digestDay = day
        digestLoading = true; digestError = null
        try {
            val (f, raw) = FeedRepo.digest(getApplication(), day)
            digest = f; digestRaw = raw
        } catch (e: Exception) { digestError = "Couldn't load the digest: ${e.message}" }
        runCatching { digestDates = FeedRepo.digestDates(getApplication()) }
        digestLoading = false
    }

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

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            Prefs.setSaveFolderUri(this, uri.toString())
            vm.folderVersion++
            AutoSaveWorker.runOnceNow(this)
            MailWorker.runOnceNow(this)
        }
    }

    // Export: "Save" asks Android where to put the file, then writes the text there.
    private var pendingSave: String? = null
    private fun writePending(uri: Uri?) {
        val text = pendingSave; pendingSave = null
        if (uri != null && text != null) runCatching {
            contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
        }
    }
    private val saveMd = registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { writePending(it) }
    private val saveJson = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { writePending(it) }

    private fun saveText(name: String, text: String) {
        pendingSave = text
        if (name.endsWith(".json")) saveJson.launch(name) else saveMd.launch(name)
    }

    private fun shareText(title: String, text: String) {
        if (text.length > 300_000) { saveText("trendwatch-digest.md", text); return }   // too big for the share sheet
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, title))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
        RefreshWorker.schedule(this)
        AutoSaveWorker.schedule(this)
        MailWorker.schedule(this)
        ProfileCheckWorker.schedule(this)
        AutoSaveWorker.runOnceNow(this)   // catch up on anything unsaved every time the app opens
        MailWorker.runOnceNow(this)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) {
            App(
                vm, { t, x -> shareText(t, x) }, { n, x -> saveText(n, x) }, { pickFolder.launch(null) },
                onCheckProfilesNow = {
                    ProfileCheckWorker.runOnceNow(this)
                    android.widget.Toast.makeText(this, "Checking profiles… results show on each profile in about a minute", android.widget.Toast.LENGTH_LONG).show()
                },
                onLoginFacebook = { startActivity(Intent(this, FacebookLoginActivity::class.java)) },
            )
        } } }
    }
}

private val TABS = listOf("all", "stories", "products", "videos", "topics", "science", "business", "safety")
private val SORTS = listOf("Heat", "Velocity", "Growth", "Newest")

fun fmt(n: Double): String = when {
    n >= 1e6 -> "%.1fM".format(n / 1e6)
    n >= 1e3 -> "%.1fK".format(n / 1e3)
    n == n.toLong().toDouble() -> n.toLong().toString()
    else -> "%.1f".format(n)
}

@Composable
fun App(
    vm: FeedVM, onShare: (String, String) -> Unit, onSave: (String, String) -> Unit, onChooseFolder: () -> Unit,
    onCheckProfilesNow: () -> Unit, onLoginFacebook: () -> Unit,
) {
    var screen by remember { mutableStateOf("feed") }
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Box(Modifier.weight(1f)) {
            when (screen) {
                "feed" -> FeedScreen(vm)
                "today" -> DigestScreen(vm, onShare, onSave, onChooseFolder)
                "growth" -> GrowthScreen()
                else -> ProfilesScreen(onCheckProfilesNow, onLoginFacebook)
            }
        }
        NavigationBar(windowInsets = WindowInsets(0, 0, 0, 0)) {
            NavigationBarItem(selected = screen == "feed", onClick = { screen = "feed" },
                icon = { Text("📰") }, label = { Text("Feed") })
            NavigationBarItem(selected = screen == "today", onClick = { screen = "today" },
                icon = { Text("📅") }, label = { Text("Today") })
            NavigationBarItem(selected = screen == "profiles", onClick = { screen = "profiles" },
                icon = { Text("👤") }, label = { Text("Profiles") })
            NavigationBarItem(selected = screen == "growth", onClick = { screen = "growth" },
                icon = { Text("🚀") }, label = { Text("Growth") })
        }
    }
}

@Composable
fun DigestScreen(vm: FeedVM, onShare: (String, String) -> Unit, onSave: (String, String) -> Unit, onChooseFolder: () -> Unit) {
    LaunchedEffect(Unit) { if (vm.digest == null) vm.loadDigest(null) }
    val d = vm.digest
    var open by remember { mutableStateOf(setOf<String>()) }
    val grouped = d?.items.orEmpty().groupBy { it.category }
    val order = CATEGORY_LABELS.keys.toList() + grouped.keys.filter { it !in CATEGORY_LABELS }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Daily digest", style = MaterialTheme.typography.headlineSmall)
                Text(if (d == null) "Not loaded yet" else "${d.date ?: ""} · ${d.runs} collections · ${d.items.size} items",
                    style = MaterialTheme.typography.labelSmall)
            }
            TextButton({ vm.loadDigest() }, enabled = !vm.digestLoading) { Text(if (vm.digestLoading) "…" else "Refresh") }
        }
        run {
            vm.folderVersion // read so this row recomposes once a folder is chosen
            val c = LocalContext.current
            val chosen = Prefs.saveFolderUri(c) != null
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (chosen) "Auto-save folder: chosen" else "Auto-save folder: not set — pick one to turn on auto-save",
                    Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                )
                TextButton(onChooseFolder) { Text(if (chosen) "Change folder" else "Choose save folder") }
            }
        }
        if (vm.digestDates.size > 1) LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(vm.digestDates) { day ->
                val latest = vm.digestDates.first()
                FilterChip((vm.digestDay ?: latest) == day, { vm.loadDigest(if (day == latest) null else day) }, { Text(day) })
            }
        }
        if (d != null && d.items.isNotEmpty()) Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ onShare("TrendWatch ${d.date ?: ""}", digestMarkdown(d)) }) { Text("Share") }
            OutlinedButton({ onSave("trendwatch-${d.date ?: "digest"}.md", digestMarkdown(d)) }) { Text("Save .md") }
            OutlinedButton({ vm.digestRaw?.let { onSave("trendwatch-${d.date ?: "digest"}.json", it) } }) { Text("Save .json") }
        }
        vm.digestError?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
        if (d != null && d.items.isEmpty()) Text("No items collected for this day yet.", Modifier.padding(16.dp))

        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            order.forEach { cat ->
                val rows = grouped[cat].orEmpty().sortedByDescending { it.heat }
                if (rows.isEmpty()) return@forEach
                val isOpen = cat in open
                item(key = "h-$cat") {
                    Card(Modifier.fillMaxWidth().clickable { open = if (isOpen) open - cat else open + cat }) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(CATEGORY_LABELS[cat] ?: cat, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Text("${rows.size}  " + if (isOpen) "▲" else "▼")
                        }
                    }
                }
                if (isOpen) items(rows, key = { it.id }) { ItemCard(it) }
            }
        }
    }
}

@Composable
fun FeedScreen(vm: FeedVM) {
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

    Column(Modifier.fillMaxSize()) {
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
        if (shown.isEmpty() && !vm.loading && tab == "products") {
            Text("No product sources yet. Lazada and Shopee can be added later.", Modifier.padding(16.dp))
        } else if (shown.isEmpty() && !vm.loading) {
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
    var mailboxEmail by remember { mutableStateOf(Prefs.mailboxEmail(c)) }
    var mailboxPassword by remember { mutableStateOf(Prefs.mailboxAppPassword(c)) }
    var profileHours by remember { mutableStateOf(Prefs.profileCheckIntervalHours(c).toString()) }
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
                Text("Harvest mailbox", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(mailboxEmail, { mailboxEmail = it }, singleLine = true,
                    label = { Text("Mailbox email") })
                OutlinedTextField(mailboxPassword, { mailboxPassword = it }, singleLine = true,
                    label = { Text("Mailbox app password") })
                Text("Profiles", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(profileHours, { profileHours = it }, singleLine = true,
                    label = { Text("Check profiles every (hours)") })
            }
        },
        confirmButton = {
            TextButton({
                Prefs.setFeedUrl(c, url)
                Prefs.setNotify(c, notify)
                threshold.toDoubleOrNull()?.let { Prefs.setThreshold(c, it) }
                Prefs.setMailboxEmail(c, mailboxEmail)
                Prefs.setMailboxAppPassword(c, mailboxPassword)
                MailWorker.runOnceNow(c)
                profileHours.toIntOrNull()?.let { Prefs.setProfileCheckIntervalHours(c, it); ProfileCheckWorker.schedule(c) }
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
                item.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                val host = runCatching { Uri.parse(item.url).host }.getOrNull()
                if (host != null) Text("🔗 $host", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (item.history.size >= 2) Spark(item.history, Modifier.fillMaxWidth().height(28.dp).padding(top = 6.dp))
            }
        }
    }
}
