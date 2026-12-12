package com.neitl.rear.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class ReleaseInfo(
    val tagName: String,
    val version: String,
    val title: String,
    val notes: String,
    val apkName: String,
    val downloadUrl: String,
    val sizeBytes: Long
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String, val latestVersion: String?) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

object RearUpdater {

    const val RELEASES_LATEST_URL = "https://api.github.com/repos/zimin3d/neitl-rear/releases/latest"
    private const val EXPECTED_PACKAGE = "com.neitl.rear"
    private const val PINNED_CERT_SHA256 =
        "134acbb7c011f023561636568af83327838fe2987260fd446eb60d19678badee"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 5
    private const val MAX_JSON_BYTES = 512 * 1024
    private const val MAX_APK_BYTES = 50L * 1024L * 1024L
    private const val UPDATES_DIR = "updates"

    internal val ALLOWED_HOSTS: Set<String> = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    fun checkForUpdate(
        currentVersion: String,
        endpointUrl: String = RELEASES_LATEST_URL
    ): UpdateCheckResult {
        if (!isHttpsUrl(endpointUrl) || !isAllowedHost(endpointUrl)) {
            return UpdateCheckResult.Error("Небезопасный URL обновлений")
        }
        var conn: HttpURLConnection? = null
        return try {
            conn = openHttpsConnection(endpointUrl, currentVersion, READ_TIMEOUT_MS, acceptJson = true)
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                return UpdateCheckResult.UpToDate(currentVersion, null)
            }
            if (code !in 200..299) {
                return UpdateCheckResult.Error("GitHub API: HTTP $code")
            }
            val body = readUtf8Bounded(conn.inputStream, MAX_JSON_BYTES)
            val release = parseReleaseJson(body)
                ?: return UpdateCheckResult.Error("В релизе нет APK")
            if (isNewerVersion(release.version, currentVersion)) {
                UpdateCheckResult.UpdateAvailable(release)
            } else {
                UpdateCheckResult.UpToDate(currentVersion, release.version)
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error(e.message?.takeIf { it.isNotBlank() } ?: "Ошибка сети")
        } finally {
            conn?.disconnect()
        }
    }

    fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        currentVersion: String,
        onProgress: (Int) -> Unit
    ): File {
        if (!isHttpsUrl(release.downloadUrl) || !isAllowedHost(release.downloadUrl)) {
            throw IOException("Неразрешённый URL загрузки")
        }

        val updatesDir = File(context.cacheDir, UPDATES_DIR)
        if (!updatesDir.exists()) updatesDir.mkdirs()
        updatesDir.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(".apk") || f.name.endsWith(".part"))) f.delete()
        }

        val safeName = sanitizeApkFileName(release.apkName)
        val partFile = File(updatesDir, "$safeName.part")
        val targetFile = File(updatesDir, safeName)

        var conn: HttpURLConnection? = null
        try {
            conn = openHttpsConnection(release.downloadUrl, currentVersion, DOWNLOAD_READ_TIMEOUT_MS, acceptJson = false)
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Ошибка загрузки APK (HTTP $code)")
            }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: release.sizeBytes
            var downloaded = 0L
            var lastPct = -1

            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        downloaded += n
                        if (downloaded > MAX_APK_BYTES) {
                            throw IOException("Размер APK превышает лимит (50 МБ)")
                        }
                        output.write(buf, 0, n)
                        if (total > 0L) {
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!partFile.renameTo(targetFile)) {
                throw IOException("Не удалось сохранить APK")
            }

            @Suppress("DEPRECATION")
            val archiveInfo = context.packageManager.getPackageArchiveInfo(
                targetFile.absolutePath,
                PackageManager.GET_SIGNATURES
            )
            if (archiveInfo?.packageName != EXPECTED_PACKAGE) {
                targetFile.delete()
                throw IOException("Неверный пакет APK (${archiveInfo?.packageName})")
            }
            if (!verifyPinnedSignature(archiveInfo)) {
                targetFile.delete()
                throw IOException("Подпись APK не совпадает с ключом NEITL Rear")
            }

            onProgress(100)
            return targetFile
        } catch (e: Exception) {
            partFile.delete()
            throw e
        } finally {
            conn?.disconnect()
        }
    }

    fun installApk(activity: Activity, apkFile: File): Boolean {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            try {
                activity.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                )
            } catch (_: Exception) {
            }
            return false
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(intent)
        return true
    }

    @Suppress("DEPRECATION")
    private fun verifyPinnedSignature(archiveInfo: android.content.pm.PackageInfo?): Boolean {
        val sigs = archiveInfo?.signatures ?: return false
        if (sigs.isEmpty()) return false
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.any { sig ->
            val hex = md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
            MessageDigest.isEqual(hex.toByteArray(), PINNED_CERT_SHA256.toByteArray())
        }
    }

    internal fun parseReleaseJson(rawJson: String): ReleaseInfo? {
        return try {
            val root = JSONObject(rawJson)
            if (root.optBoolean("draft", false)) return null
            val tagName = root.optString("tag_name", "").trim()
            if (tagName.isEmpty()) return null
            val assets = root.optJSONArray("assets") ?: return null
            var bestName = ""
            var bestUrl = ""
            var bestSize = 0L
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name", "").trim()
                val url = asset.optString("browser_download_url", "").trim()
                if (!name.lowercase().endsWith(".apk") || !isHttpsUrl(url)) continue
                bestName = name
                bestUrl = url
                bestSize = asset.optLong("size", 0L)
                if (name.lowercase().contains("rear")) break
            }
            if (bestUrl.isEmpty()) return null
            ReleaseInfo(
                tagName = tagName,
                version = normalizeVersion(tagName),
                title = root.optString("name", "").trim().ifEmpty { tagName },
                notes = root.optString("body", "").trim(),
                apkName = bestName,
                downloadUrl = bestUrl,
                sizeBytes = bestSize
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun isHttpsUrl(url: String): Boolean {
        val t = url.trim()
        return t.startsWith("https://", ignoreCase = true) && t.length > "https://".length
    }

    internal fun isAllowedHost(url: String): Boolean {
        return try {
            URL(url.trim()).host.lowercase() in ALLOWED_HOSTS
        } catch (_: Exception) {
            false
        }
    }

    internal fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V")

    internal fun isNewerVersion(remote: String, current: String): Boolean =
        compareVersions(remote, current) > 0

    internal fun compareVersions(a: String, b: String): Int {
        val baseA = normalizeVersion(a).substringBefore("+").substringBefore("-")
        val baseB = normalizeVersion(b).substringBefore("+").substringBefore("-")
        val partsA = baseA.split(".").map { it.toIntOrNull() ?: 0 }
        val partsB = baseB.split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(partsA.size, partsB.size)
        for (i in 0 until maxLen) {
            val va = partsA.getOrElse(i) { 0 }
            val vb = partsB.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    internal fun sanitizeApkFileName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
        val resolved = if (base.isEmpty()) "neitl-rear-update.apk" else base
        return if (resolved.lowercase().endsWith(".apk")) resolved else "$resolved.apk"
    }

    private fun readUtf8Bounded(stream: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        stream.use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) throw IOException("Ответ сервера превышает лимит")
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun openHttpsConnection(
        initialUrl: String,
        currentVersion: String,
        readTimeoutMs: Int,
        acceptJson: Boolean
    ): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!isHttpsUrl(currentUrl) || !isAllowedHost(currentUrl)) {
                throw IOException("Редирект на неразрешённый хост отклонён")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", "NEITL-Rear/$currentVersion")
                if (acceptJson) setRequestProperty("Accept", "application/vnd.github+json")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")?.trim()
                conn.disconnect()
                if (loc.isNullOrEmpty()) throw IOException("Пустой редирект ($code)")
                currentUrl = URL(URL(currentUrl), loc).toString()
                continue
            }
            return conn
        }
        throw IOException("Слишком много редиректов")
    }
}
