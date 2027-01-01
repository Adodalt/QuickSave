package com.quicksave.app.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateManifest(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val changelog: String
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val manifest: UpdateManifest) : UpdateCheckResult
    data class UpToDate(val currentVersionName: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

object UpdateManager {
    private const val TAG = "QuickSaveUpdater"
    const val VERSION_JSON_URL = "https://adodalt.github.io/QuickSave/version.json"
    private const val UPDATES_SUBDIR = "updates"
    private const val UPDATE_APK_FILENAME = "quicksave-update.apk"

    fun getCurrentVersionCode(context: Context): Long {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            PackageInfoCompat.getLongVersionCode(info)
        } catch (_: Exception) {
            0L
        }
    }

    fun getCurrentVersionName(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }
    }

    fun parseVersionManifest(jsonText: String): UpdateManifest {
        val map = parseFlatJsonObject(jsonText)
        val versionCode = (map["versionCode"] as? Number)?.toLong()
            ?: throw IllegalArgumentException("Missing or invalid versionCode")
        val versionName = (map["versionName"] as? String)?.trim()
            ?: throw IllegalArgumentException("Missing versionName")
        val apkUrl = (map["apkUrl"] as? String)?.trim()
            ?: throw IllegalArgumentException("Missing apkUrl")
        val sha256 = (map["sha256"] as? String)?.trim()?.lowercase()
            ?: throw IllegalArgumentException("Missing sha256")
        val changelog = (map["changelog"] as? String)?.trim().orEmpty()
        require(versionCode > 0L) { "Invalid versionCode" }
        require(versionName.isNotEmpty()) { "Missing versionName" }
        require(apkUrl.startsWith("https://")) { "apkUrl must use HTTPS" }
        require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Invalid sha256 digest in version.json"
        }
        return UpdateManifest(
            versionCode = versionCode,
            versionName = versionName,
            apkUrl = apkUrl,
            sha256 = sha256,
            changelog = changelog
        )
    }

    /**
     * Minimal RFC 8259 JSON object parser (strings, integers, booleans, null) with zero Android
     * framework stub dependency so manifest parsing runs identically on Android and JVM unit tests.
     */
    private fun parseFlatJsonObject(src: String): Map<String, Any?> {
        var i = 0
        val n = src.length
        fun skipWs() {
            while (i < n && src[i].isWhitespace()) i++
        }
        fun parseString(): String {
            require(i < n && src[i] == '"') { "Expected '\"' at index $i" }
            i++
            val sb = StringBuilder()
            while (i < n) {
                val c = src[i++]
                if (c == '"') return sb.toString()
                if (c == '\\') {
                    require(i < n) { "Unterminated escape in JSON string" }
                    when (val esc = src[i++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            require(i + 4 <= n) { "Invalid unicode escape" }
                            sb.append(src.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        else -> throw IllegalArgumentException("Invalid JSON escape \\$esc")
                    }
                } else {
                    sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }
        fun parseValue(): Any? {
            skipWs()
            require(i < n) { "Unexpected end of JSON" }
            return when (src[i]) {
                '"' -> parseString()
                't' -> {
                    require(src.startsWith("true", i)) { "Invalid token at $i" }
                    i += 4; true
                }
                'f' -> {
                    require(src.startsWith("false", i)) { "Invalid token at $i" }
                    i += 5; false
                }
                'n' -> {
                    require(src.startsWith("null", i)) { "Invalid token at $i" }
                    i += 4; null
                }
                else -> {
                    val start = i
                    while (i < n && (src[i].isDigit() || src[i] in "-+.eE")) i++
                    val token = src.substring(start, i)
                    require(token.isNotEmpty()) { "Unexpected character '${src[i]}' at $i" }
                    token.toLongOrNull() ?: token.toDouble()
                }
            }
        }

        skipWs()
        require(i < n && src[i] == '{') { "Expected '{' at start of JSON object" }
        i++
        val result = LinkedHashMap<String, Any?>()
        skipWs()
        if (i < n && src[i] == '}') return result
        while (true) {
            skipWs()
            val key = parseString()
            skipWs()
            require(i < n && src[i] == ':') { "Expected ':' after key '$key'" }
            i++
            result[key] = parseValue()
            skipWs()
            require(i < n) { "Unterminated JSON object" }
            when (src[i++]) {
                ',' -> continue
                '}' -> return result
                else -> throw IllegalArgumentException("Expected ',' or '}' at index ${i - 1}")
            }
        }
    }

    fun isUpdateAvailable(currentVersionCode: Long, manifest: UpdateManifest): Boolean {
        return manifest.versionCode > currentVersionCode
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun verifySha256(file: File, expectedHex: String): Boolean {
        if (!file.exists() || expectedHex.isBlank()) return false
        return computeSha256(file).equals(expectedHex.trim(), ignoreCase = true)
    }

    suspend fun checkForUpdate(
        context: Context,
        manifestUrl: String = VERSION_JSON_URL
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val currentCode = getCurrentVersionCode(context)
        val currentName = getCurrentVersionName(context)
        try {
            val connection = openConnectionFollowingRedirects(manifestUrl, timeoutMs = 10_000)
            try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    return@withContext UpdateCheckResult.Error("Update server returned HTTP $code")
                }
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val manifest = parseVersionManifest(body)
                if (isUpdateAvailable(currentCode, manifest)) {
                    UpdateCheckResult.UpdateAvailable(manifest)
                } else {
                    UpdateCheckResult.UpToDate(currentName)
                }
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Update check failed: ${e.message}")
            UpdateCheckResult.Error(e.localizedMessage ?: "Unable to check for updates")
        }
    }

    /**
     * Downloads the update APK to cacheDir/updates/ and verifies its SHA-256 checksum
     * before returning the verified File.
     */
    suspend fun downloadAndVerifyApk(
        context: Context,
        manifest: UpdateManifest,
        onProgress: (Float) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, UPDATES_SUBDIR).apply { mkdirs() }
        val apkFile = File(updatesDir, UPDATE_APK_FILENAME)
        if (apkFile.exists()) apkFile.delete()

        val connection = openConnectionFollowingRedirects(manifest.apkUrl, timeoutMs = 30_000)
        try {
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                throw IllegalStateException("APK download failed with HTTP $responseCode")
            }

            val totalBytes = connection.contentLengthLong
            var downloadedBytes = 0L

            connection.inputStream.use { input ->
                FileOutputStream(apkFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        if (totalBytes > 0L) {
                            onProgress((downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (apkFile.exists()) apkFile.delete()
            throw e
        } finally {
            connection.disconnect()
        }

        if (!verifySha256(apkFile, manifest.sha256)) {
            apkFile.delete()
            throw SecurityException("Downloaded APK failed SHA-256 integrity verification")
        }

        onProgress(1f)
        apkFile
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return context.packageManager.canRequestPackageInstalls()
    }

    fun createUnknownSourcesSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Installs a verified APK via PackageInstaller (recommended on Android 10-16) with
     * FileProvider ACTION_VIEW fallback if PackageInstaller fails.
     */
    fun installApk(context: Context, apkFile: File) {
        try {
            installViaPackageInstaller(context, apkFile)
        } catch (e: Exception) {
            Log.w(TAG, "PackageInstaller failed (${e.message}); falling back to FileProvider install.")
            installViaFileProvider(context, apkFile)
        }
    }

    private fun installViaPackageInstaller(context: Context, apkFile: File) {
        val packageInstaller = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apkFile.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }

        val sessionId = packageInstaller.createSession(params)
        packageInstaller.openSession(sessionId).use { session ->
            session.openWrite("quicksave_update.apk", 0, apkFile.length()).use { out ->
                FileInputStream(apkFile).use { input ->
                    input.copyTo(out)
                }
                session.fsync(out)
            }

            val callbackIntent = Intent(context, UpdateInstallReceiver::class.java).apply {
                action = UpdateInstallReceiver.ACTION_INSTALL_STATUS
            }
            // PackageInstaller populates EXTRA_STATUS and EXTRA_INTENT on commit, so FLAG_MUTABLE is required on API 31+.
            val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            val statusIntent = PendingIntent.getBroadcast(
                context,
                sessionId,
                callbackIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag
            )
            session.commit(statusIntent.intentSender)
        }
    }

    private fun installViaFileProvider(context: Context, apkFile: File) {
        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
    }

    private fun openConnectionFollowingRedirects(urlString: String, timeoutMs: Int): HttpURLConnection {
        var currentUrl = urlString
        var redirects = 0
        while (redirects < 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "QuickSave-Android-Updater")
                setRequestProperty("Cache-Control", "no-cache")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect missing Location header")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                redirects++
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects while fetching $urlString")
    }
}
