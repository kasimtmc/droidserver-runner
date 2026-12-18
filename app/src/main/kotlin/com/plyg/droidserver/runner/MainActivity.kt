package com.plyg.droidserver.runner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.DateFormat
import java.util.Date

/** Durum ekranı: DroidServer'la eşleşme, SMS izni, gönderim sayacı, güncelleme denetimi. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { Screen() }
            }
        }
    }

    /** Kurulu DroidServer paketleri ve imza eşleşmesi. */
    private fun clients(): List<Pair<String, Boolean>> = Runner.CLIENTS.mapNotNull { p ->
        runCatching { packageManager.getPackageInfo(p, 0) }.getOrNull()?.let { p to (packageManager.checkSignatures(packageName, p) == PackageManager.SIGNATURE_MATCH) }
    }

    @Composable
    private fun Screen() {
        val scope = rememberCoroutineScope()
        var tick by remember { mutableIntStateOf(0) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
        var asked by remember { mutableStateOf(false) }
        var update by remember { mutableStateOf<String?>(null) }
        var updateUrl by remember { mutableStateOf<String?>(null) }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { asked = true; tick++ }
        val mediaLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }

        val granted = remember(tick) { Runner.smsPermission(this) }
        val clients = remember(tick) { clients() }

        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.intro), style = MaterialTheme.typography.bodyMedium)

            Section(stringResource(R.string.section_droidserver)) {
                if (clients.isEmpty()) Text(stringResource(R.string.ds_missing))
                clients.forEach { (p, ok) ->
                    Text(if (ok) stringResource(R.string.ds_ok, p) else stringResource(R.string.ds_foreign, p))
                }
            }

            Section(stringResource(R.string.section_sms)) {
                if (!Runner.telephony(this@MainActivity)) {
                    Text(stringResource(R.string.err_no_telephony))
                } else if (granted) {
                    Text(stringResource(R.string.sms_granted))
                } else {
                    Text(stringResource(R.string.sms_missing))
                    Button(onClick = { launcher.launch(Manifest.permission.SEND_SMS) }) { Text(stringResource(R.string.sms_grant)) }
                    if (asked) {
                        // İzin penceresi açılmadıysa: "kısıtlı ayarlar" (Play dışından kurulan uygulamalar) ya da kalıcı ret.
                        Text(stringResource(R.string.sms_restricted), style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                        }) { Text(stringResource(R.string.open_settings)) }
                    }
                }
                val count = remember(tick) { Runner.Stats.count(this@MainActivity) }
                val last = remember(tick) { Runner.Stats.last(this@MainActivity) }
                Text(
                    if (count == 0) stringResource(R.string.sent_none)
                    else stringResource(R.string.sent_count, count, DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(last))),
                    style = MaterialTheme.typography.bodySmall,
                )
                remember(tick) { Runner.Stats.error(this@MainActivity) }?.let { Text(stringResource(R.string.last_error, it), style = MaterialTheme.typography.bodySmall) }
                Text(stringResource(R.string.sms_note), style = MaterialTheme.typography.bodySmall)
            }

            if (Runner.containers(this@MainActivity)) Section(stringResource(R.string.section_media)) {
                val media = remember(tick) { Runner.mediaPermission(this@MainActivity) }
                if (media) Text(stringResource(R.string.media_granted))
                else {
                    Text(stringResource(R.string.media_missing))
                    Button(onClick = { mediaLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE) }) { Text(stringResource(R.string.media_grant)) }
                }
            }

            Section(stringResource(R.string.section_update)) {
                OutlinedButton(onClick = {
                    update = getString(R.string.update_checking)
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { latest() } }
                        r.onSuccess { (tag, url) ->
                            val v = tag.removePrefix("v")
                            if (v == BuildConfig.VERSION_NAME) { update = getString(R.string.update_none); updateUrl = null }
                            else { update = getString(R.string.update_available, v); updateUrl = url }
                        }.onFailure { update = getString(R.string.update_failed, it.message ?: it.javaClass.simpleName) }
                    }
                }) { Text(stringResource(R.string.update_check)) }
                update?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                updateUrl?.let { u -> Button(onClick = { open(u) }) { Text(stringResource(R.string.update_open)) } }
                OutlinedButton(onClick = { open(REPO) }) { Text(stringResource(R.string.open_repo)) }
            }
        }
    }

    @Composable
    private fun Section(title: String, content: @Composable () -> Unit) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                content()
            }
        }
    }

    private fun open(url: String) = runCatching { startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }

    /** GitHub'daki son sürüm: etiket ve sayfa adresi. */
    private fun latest(): Pair<String, String> {
        val c = URL("https://api.github.com/repos/kasimtmc/droidserver-runner/releases/latest").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "DroidServer-Runner/${BuildConfig.VERSION_NAME}")
        try {
            if (c.responseCode != 200) error("HTTP ${c.responseCode}")
            val j = JSONObject(c.inputStream.bufferedReader().readText())
            return j.getString("tag_name") to j.getString("html_url")
        } finally {
            c.disconnect()
        }
    }

    companion object {
        const val REPO = "https://github.com/kasimtmc/droidserver-runner"
    }
}
