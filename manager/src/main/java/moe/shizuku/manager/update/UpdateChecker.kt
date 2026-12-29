package moe.shizuku.manager.update

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.ProgressBar
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.CustomTabsHelper
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val version: String,
    val tag: String,
    val notes: String,
    val htmlUrl: String,
    val apkUrl: String,
)

/**
 * In-app self update from GitHub Releases (B12).
 *
 * - [maybePrompt]: background check at most once a day, respects the
 *   `update_check_auto` setting, never shows anything on failure
 * - [promptManual]: explicit "check for updates" from settings
 * - [downloadAndInstall]: downloads the release APK into app-private storage and
 *   hands it to the system installer; falls back to opening the release page
 */
object UpdateChecker {

    private const val TAG = "UpdateChecker"
    private const val RELEASE_API = "https://api.github.com/repos/HentaiX2007/ReShizuku/releases/latest"
    private const val KEY_LAST_CHECK = "last_update_check"
    private const val KEY_AUTO_CHECK = "update_check_auto"
    private const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Parses "v14.0.1.abc1234" / "14.0.1" into [14, 0, 1]; unknown parts count as 0. */
    internal fun parseVersion(raw: String): IntArray {
        val m = Regex("^v?(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?").find(raw.trim()) ?: return intArrayOf(0, 0, 0)
        val g = m.groupValues
        return intArrayOf(
            g[1].toIntOrNull() ?: 0,
            g[2].toIntOrNull() ?: 0,
            g[3].toIntOrNull() ?: 0,
        )
    }

    internal fun isNewer(candidate: String, current: String): Boolean {
        val c = parseVersion(candidate)
        val u = parseVersion(current)
        for (i in 0..2) {
            if (c[i] != u[i]) return c[i] > u[i]
        }
        return false
    }

    /** Fetches the latest release; returns null when there is no update or on any failure. */
    private fun fetchLatest(): UpdateInfo? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 15000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "ReShizuku/${BuildConfig.VERSION_NAME}")
            }
            val code = connection.responseCode
            if (code != 200) {
                Log.w(TAG, "releases API returned $code")
                return null
            }
            val json = JSONObject(connection.inputStream.bufferedReader().readText())
            val tag = json.optString("tag_name")
            if (tag.isEmpty()) return null

            var apkUrl = ""
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    if (asset.optString("name").endsWith("-release.apk")) {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }
            }
            val info = UpdateInfo(
                version = tag,
                tag = tag,
                notes = json.optString("body"),
                htmlUrl = json.optString("html_url"),
                apkUrl = apkUrl,
            )
            if (isNewer(tag, BuildConfig.VERSION_NAME)) info else null
        } catch (t: Throwable) {
            Log.w(TAG, "update check failed", t)
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** Automatic check: at most once per day, silent on failure. */
    fun maybePrompt(activity: Activity) {
        val prefs = ShizukuSettings.getPreferences() ?: return
        if (!prefs.getBoolean(KEY_AUTO_CHECK, true)) return
        val last = prefs.getLong(KEY_LAST_CHECK, 0L)
        if (System.currentTimeMillis() - last < CHECK_INTERVAL_MS) return
        prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()

        val context = activity.applicationContext
        scope.launch {
            val info = fetchLatest() ?: return@launch
            withContext(Dispatchers.Main) {
                if (activity.isFinishing || activity.isDestroyed) return@withContext
                showUpdateDialog(activity, info)
            }
        }
    }

    /** Manual "check for updates" from settings: always reports the result. */
    fun promptManual(activity: Activity) {
        Toast.makeText(activity, R.string.update_checking, Toast.LENGTH_SHORT).show()
        scope.launch {
            val info = fetchLatest()
            withContext(Dispatchers.Main) {
                if (activity.isFinishing || activity.isDestroyed) return@withContext
                if (info != null) {
                    showUpdateDialog(activity, info)
                } else {
                    Toast.makeText(activity, R.string.update_no_new, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showUpdateDialog(activity: Activity, info: UpdateInfo) {
        val current = BuildConfig.VERSION_NAME
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.update_dialog_title, info.version))
            .setMessage(
                activity.getString(R.string.update_dialog_message, current) +
                    "\n\n" + info.notes.trim()
            )
            .setPositiveButton(R.string.update_dialog_update) { _, _ -> downloadAndInstall(activity, info) }
            .setNegativeButton(R.string.update_dialog_later, null)
            .setNeutralButton(R.string.update_dialog_release_page) { _, _ ->
                CustomTabsHelper.launchUrlOrCopy(activity, info.htmlUrl)
            }
            .show()
    }

    private fun downloadAndInstall(activity: Activity, info: UpdateInfo) {
        if (info.apkUrl.isEmpty()) {
            CustomTabsHelper.launchUrlOrCopy(activity, info.htmlUrl)
            return
        }

        val progress = ProgressBar(activity).apply { isIndeterminate = true }
        val dialog: AlertDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_downloading)
            .setView(progress)
            .setCancelable(false)
            .show()

        val context = activity.applicationContext
        scope.launch {
            val file = try {
                download(context.filesDir, info)
            } catch (t: Throwable) {
                Log.w(TAG, "download failed", t)
                null
            }
            withContext(Dispatchers.Main) {
                dialog.dismiss()
                if (activity.isFinishing || activity.isDestroyed) return@withContext
                if (file == null) {
                    Toast.makeText(activity, R.string.update_download_failed, Toast.LENGTH_LONG).show()
                    CustomTabsHelper.launchUrlOrCopy(activity, info.htmlUrl)
                    return@withContext
                }
                try {
                    val uri = FileProvider.getUriForFile(context, context.packageName + ".update", file)
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    activity.startActivity(intent)
                } catch (t: Throwable) {
                    Log.w(TAG, "install failed", t)
                    Toast.makeText(activity, R.string.update_download_failed, Toast.LENGTH_LONG).show()
                    CustomTabsHelper.launchUrlOrCopy(activity, info.htmlUrl)
                }
            }
        }
    }

    private fun download(baseDir: File?, info: UpdateInfo): File {
        val dir = File(baseDir, "updates").apply { mkdirs() }
        val file = File(dir, "reshizuku-" + info.tag.replace(Regex("[^A-Za-z0-9._-]"), "_") + "-release.apk")
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000
                readTimeout = 60000
                setRequestProperty("User-Agent", "ReShizuku/${BuildConfig.VERSION_NAME}")
            }
            if (connection.responseCode != 200) {
                throw IllegalStateException("HTTP " + connection.responseCode)
            }
            connection.inputStream.use { input ->
                FileOutputStream(file).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                    }
                }
            }
            return file
        } finally {
            connection?.disconnect()
        }
    }
}
