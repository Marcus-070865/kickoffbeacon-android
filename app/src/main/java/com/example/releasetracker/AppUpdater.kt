package com.example.releasetracker

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class AppReleaseInfo(val version: String, val apkUrl: String)

object AppUpdater {
    private const val REPO = "Marcus-070865/kickoffbeacon-android"

    suspend fun checkLatest(): AppReleaseInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val u = "https://api.github." + "com/repos/$REPO/releases/latest"
            val conn = (URL(u).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000; readTimeout = 6000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "KickoffBeacon-Updater")
            }
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name").removePrefix("v").trim()
            val cur = BuildConfig.VERSION_NAME.removePrefix("v").trim()
            if (tag.isBlank() || !isNewer(tag, cur)) return@runCatching null
            val assets = json.optJSONArray("assets") ?: return@runCatching null
            var apkUrl = ""
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) { apkUrl = a.optString("browser_download_url"); break }
            }
            if (apkUrl.isNotBlank()) AppReleaseInfo(tag, apkUrl) else null
        }.getOrNull()
    }

    private fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split(".").map { it.toIntOrNull() ?: 0 }
        val l = local.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val rv = r.getOrElse(i) { 0 }; val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    suspend fun downloadAndInstall(context: Context, apkUrl: String) {
        val apkFile = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val out = File(dir, "update.apk")
            val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true; connectTimeout = 15000; readTimeout = 30000
            }
            conn.inputStream.use { input -> out.outputStream().use { output -> input.copyTo(output) } }
            out
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

@Composable
fun AutoUpdateBanner() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var release by remember { mutableStateOf<AppReleaseInfo?>(null) }
    var installing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { release = AppUpdater.checkLatest() }

    release?.let { info ->
        Surface(
            color = Color(0xFF065F46),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .clickable(enabled = !installing) {
                    installing = true
                    scope.launch {
                        runCatching { AppUpdater.downloadAndInstall(context, info.apkUrl) }
                        installing = false
                    }
                }
        ) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    if (installing) "⏳ Downloading KickoffBeacon v${info.version}..." else "✨ Update Available (v${info.version}) — Tap to Install",
                    color = Color(0xFF34D399),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
fun CheckUpdateIconButton() {
    val ctx = LocalContext.current; val sc = rememberCoroutineScope(); var chk by remember { mutableStateOf(false) }
    IconButton(enabled = !chk, onClick = { chk = true; Toast.makeText(ctx, "Checking for updates...", Toast.LENGTH_SHORT).show(); sc.launch { val i = AppUpdater.checkLatest(); if (i != null) { Toast.makeText(ctx, "Downloading v\${i.version}...", Toast.LENGTH_SHORT).show(); runCatching { AppUpdater.downloadAndInstall(ctx, i.apkUrl) } } else Toast.makeText(ctx, "Up to date (v\${BuildConfig.VERSION_NAME})", Toast.LENGTH_SHORT).show(); chk = false } }) {
        Icon(Icons.Default.SystemUpdate, "Check for Updates", tint = if (chk) Color(0xFFFACC15) else Color(0xFF38BDF8))
    }
}
