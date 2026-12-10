package app.trendwatch

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewmodel.compose.viewModel

class ProfilesVM(app: Application) : AndroidViewModel(app) {
    var snapshots by mutableStateOf<List<ProfileSnapshot>>(emptyList())
        private set
    fun reload() { snapshots = ProfilesStore.load(getApplication()) }
    init { reload() }
}

private fun growthOf(v: TrackedVideo): Long? {
    val views = v.views ?: return null
    val prev = v.prevViews ?: return null
    return (views - prev).takeIf { it > 0 }
}

@Composable
fun ProfilesScreen(onCheckNow: () -> Unit, onLoginFacebook: () -> Unit) {
    val c = LocalContext.current
    val vm: ProfilesVM = viewModel()
    var showAdd by remember { mutableStateOf(false) }
    var fbLoggedIn by remember { mutableStateOf(FacebookClient.isLoggedIn()) }
    // Whether each section is open. Remembered while the app is running.
    var risingOpen by rememberSaveable { mutableStateOf(true) }
    var facebookOpen by rememberSaveable { mutableStateOf(true) }
    var tiktokOpen by rememberSaveable { mutableStateOf(true) }
    var youtubeOpen by rememberSaveable { mutableStateOf(true) }
    // Refresh while this screen is open, so new check results appear without reopening the tab.
    LaunchedEffect(Unit) { while (true) { vm.reload(); fbLoggedIn = FacebookClient.isLoggedIn(); kotlinx.coroutines.delay(5000) } }

    if (showAdd) AddProfileDialog(onDismiss = { showAdd = false; vm.reload() })

    val rising = vm.snapshots.flatMap { snap -> snap.videos.map { snap.profile to it } }
        .filter { (_, v) -> growthOf(v) != null }
        .sortedByDescending { (_, v) -> growthOf(v) }
        .take(15)

    // One scrolling list: every section header is always visible, and each one opens and closes on its own.
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "top") {
            Column {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Profiles", style = MaterialTheme.typography.headlineSmall)
                        Text("${vm.snapshots.size} tracked", style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton({ onCheckNow(); vm.reload() }) { Text("Check now") }
                    TextButton({ showAdd = true }) { Text("Add") }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (fbLoggedIn) "Facebook: logged in" else "Facebook: not logged in yet",
                        Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                    )
                    TextButton({ onLoginFacebook(); fbLoggedIn = FacebookClient.isLoggedIn() }) {
                        Text(if (fbLoggedIn) "Log in again" else "Log in")
                    }
                }
            }
        }

        item(key = "rising-header") {
            SectionHeader("Rising", "${rising.size} videos", risingOpen) { risingOpen = !risingOpen }
        }
        if (risingOpen) {
            if (rising.isEmpty()) {
                item(key = "rising-empty") {
                    Text("Nothing rising yet. Growth shows after a profile has been checked twice.",
                        Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall)
                }
            } else {
                items(rising, key = { "rising-${it.first.id}-${it.second.videoId}" }) { (profile, video) ->
                    VideoRow(profile, video)
                }
            }
        }

        val sections = listOf(
            Triple(Platform.FACEBOOK, "Facebook", facebookOpen),
            Triple(Platform.TIKTOK, "TikTok", tiktokOpen),
            Triple(Platform.YOUTUBE, "YouTube", youtubeOpen),
        )
        for ((platform, label, open) in sections) {
            val snaps = vm.snapshots.filter { it.profile.platform == platform }
            item(key = "header-${platform.name}") {
                SectionHeader(label, if (snaps.size == 1) "1 profile" else "${snaps.size} profiles", open) {
                    when (platform) {
                        Platform.FACEBOOK -> facebookOpen = !facebookOpen
                        Platform.TIKTOK -> tiktokOpen = !tiktokOpen
                        Platform.YOUTUBE -> youtubeOpen = !youtubeOpen
                    }
                }
            }
            if (open) {
                if (snaps.isEmpty()) {
                    item(key = "empty-${platform.name}") {
                        Text("No $label profiles added yet.", Modifier.padding(horizontal = 8.dp),
                            style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    items(snaps, key = { it.profile.id }) { snap ->
                        ProfileSection(snap, onRemove = { ProfilesStore.removeProfile(c, snap.profile.id); vm.reload() })
                    }
                }
            }
        }
    }
}

/** A section title row that is always shown; tapping it opens or closes the section below it. */
@Composable
private fun SectionHeader(title: String, count: String, open: Boolean, onToggle: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().clickable(onClick = onToggle),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(count, style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(10.dp))
            Text(if (open) "▾" else "▸", style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun ProfileSection(snap: ProfileSnapshot, onRemove: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(snap.profile.name, style = MaterialTheme.typography.titleSmall)
                    Text("${snap.videos.size} videos tracked",
                        style = MaterialTheme.typography.labelSmall)
                }
                TextButton(onRemove) { Text("Remove") }
            }
            val st = snap.profile
            Text(
                if (st.lastStatusAt == 0L) "Not checked yet" else "Last check ${checkTime(st.lastStatusAt)}: ${st.lastStatus}",
                style = MaterialTheme.typography.labelSmall,
            )
            snap.videos.sortedByDescending { it.views ?: 0 }.take(5).forEach { v ->
                Spacer(Modifier.height(4.dp))
                VideoRow(snap.profile, v)
            }
        }
    }
}

private fun checkTime(ms: Long): String {
    val f = java.text.SimpleDateFormat("MMM d HH:mm", java.util.Locale.US)
    f.timeZone = java.util.TimeZone.getTimeZone("Asia/Manila")
    return f.format(java.util.Date(ms))
}

@Composable
private fun VideoRow(profile: Profile, v: TrackedVideo) {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Column(Modifier.weight(1f)) {
            Text(v.title, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            val growth = growthOf(v)
            val parts = listOfNotNull(
                v.views?.let { "${fmt(it.toDouble())} views" },
                v.likes?.let { "${fmt(it.toDouble())} likes" },
                growth?.let { "▲ +${fmt(it.toDouble())} since last check" },
            )
            if (parts.isNotEmpty()) Text(parts.joinToString("  ·  "), style = MaterialTheme.typography.labelSmall)
        }
        TextButton({ runCatching { uri.openUri(v.url) } }) { Text("Open") }
    }
}

@Composable
private fun AddProfileDialog(onDismiss: () -> Unit) {
    val c = LocalContext.current
    var platform by remember { mutableStateOf(Platform.YOUTUBE) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a profile") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Platform.values().forEach { p ->
                        FilterChip(platform == p, { platform = p }, { Text(p.name.lowercase().replaceFirstChar { it.uppercase() }) })
                    }
                }
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") })
                OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("Profile link") })
            }
        },
        confirmButton = {
            TextButton({
                if (url.isNotBlank()) {
                    ProfilesStore.addProfile(c, platform, name.ifBlank { url }, url)
                    ProfileCheckWorker.runOnceNow(c)
                }
                onDismiss()
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}
