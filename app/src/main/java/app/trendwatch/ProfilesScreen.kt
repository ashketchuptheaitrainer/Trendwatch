package app.trendwatch

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
    // Refresh while this screen is open, so new check results appear without reopening the tab.
    LaunchedEffect(Unit) { while (true) { vm.reload(); fbLoggedIn = FacebookClient.isLoggedIn(); kotlinx.coroutines.delay(5000) } }

    if (showAdd) AddProfileDialog(onDismiss = { showAdd = false; vm.reload() })

    val rising = vm.snapshots.flatMap { snap -> snap.videos.map { snap.profile to it } }
        .filter { (_, v) -> growthOf(v) != null }
        .sortedByDescending { (_, v) -> growthOf(v) }
        .take(15)

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Profiles", style = MaterialTheme.typography.headlineSmall)
                Text("${vm.snapshots.size} tracked", style = MaterialTheme.typography.labelSmall)
            }
            TextButton({ onCheckNow(); vm.reload() }) { Text("Check now") }
            TextButton({ showAdd = true }) { Text("Add") }
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (fbLoggedIn) "Facebook: logged in" else "Facebook: not logged in yet",
                Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
            )
            TextButton({ onLoginFacebook(); fbLoggedIn = FacebookClient.isLoggedIn() }) {
                Text(if (fbLoggedIn) "Log in again" else "Log in")
            }
        }

        if (rising.isNotEmpty()) {
            Text("Rising", Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                style = MaterialTheme.typography.titleMedium)
            Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rising.forEach { (profile, video) -> VideoRow(profile, video) }
            }
        }

        Text("All profiles", Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
            style = MaterialTheme.typography.titleMedium)

        if (vm.snapshots.isEmpty()) {
            Text("No profiles added yet. Tap Add to track a YouTube, TikTok or Facebook page.",
                Modifier.padding(16.dp))
        }

        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(vm.snapshots, key = { it.profile.id }) { snap ->
                ProfileSection(snap, onRemove = { ProfilesStore.removeProfile(c, snap.profile.id); vm.reload() })
            }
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
                    Text("${snap.profile.platform.name.lowercase().replaceFirstChar { it.uppercase() }} · ${snap.videos.size} videos tracked",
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
