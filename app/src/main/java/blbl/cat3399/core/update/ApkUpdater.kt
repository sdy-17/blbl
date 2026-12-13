package blbl.cat3399.core.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import blbl.cat3399.BuildConfig
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.net.awaitBody
import blbl.cat3399.core.net.ipv4OnlyDns
import blbl.cat3399.core.net.readLimited
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

object ApkUpdater {
    private const val PACKAGE = "io.github.sdy17.bilideck"
    private const val SERVER = "https://tv.donghub.top"
    private const val ROOT = "/public/apps/bilideck"
    private const val APK_PATH = "$ROOT/latest.apk"
    private const val MAX_BYTES = 110L * 1024L * 1024L
    private const val COOLDOWN_MS = 5_000L
    private val keyPattern = Regex("[0-9a-f]{32}")
    private val digestPattern = Regex("[0-9a-fA-F]{64}")
    private val namePattern = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}")

    class NoPublishedReleaseException : IllegalStateException()
    class InvalidUpdateKeyException : IllegalStateException()
    class UnverifiedUpdateException : IllegalStateException()

    val enabled: Boolean
        get() = canSelfUpdate(BuildConfig.BUILD_TYPE, BuildConfig.DEBUG, BuildConfig.APPLICATION_ID)

    val hasUpdateKey: Boolean
        get() = enabled && keyPattern.matches(BuildConfig.APP_UPDATE_KEY)

    internal fun canSelfUpdate(type: String, debug: Boolean, appId: String) =
        type == "release" && !debug && appId == PACKAGE

    @Volatile
    private var lastStartedAtMs: Long = 0L

    // A separate client has no account cookies, request logger or shared signing interceptor.
    // Do not let OkHttp forward the private header, even to a redirect on the same host.
    internal val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(ipv4OnlyDns { BiliClient.prefs.ipv4OnlyEnabled })
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    fun evictConnections() = client.connectionPool.evictAll()

    internal fun request(apk: Boolean, key: String): Request {
        if (!keyPattern.matches(key)) throw InvalidUpdateKeyException()
        val path = if (apk) APK_PATH else "$ROOT/latest.json"
        return Request.Builder()
            .url("$SERVER$path")
            .header("Cache-Control", "no-store")
            .header("Accept-Encoding", "identity")
            .header("X-App-Update-Key", key)
            .build()
    }

    internal fun checkStatus(code: Int) {
        when (code) {
            200 -> Unit
            401, 403 -> throw InvalidUpdateKeyException()
            404 -> throw NoPublishedReleaseException()
            in 300..399 -> throw UnverifiedUpdateException()
            else -> throw IOException("Update service HTTP $code")
        }
    }

    sealed class Progress {
        data object Verifying : Progress()

        data object Connecting : Progress()

        data class Downloading(
            val downloadedBytes: Long,
            val totalBytes: Long?,
            val bytesPerSecond: Long,
        ) : Progress() {
            val percent: Int? =
                totalBytes?.takeIf { it > 0 }?.let { total ->
                    ((downloadedBytes.toDouble() / total.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
                }

            val hint: String =
                buildString {
                    if (totalBytes != null && totalBytes > 0) {
                        append("${formatBytes(downloadedBytes)} / ${formatBytes(totalBytes)}")
                    } else {
                        append(formatBytes(downloadedBytes))
                    }
                    if (bytesPerSecond > 0) append("（${formatBytes(bytesPerSecond)}/s）")
                }
        }
    }

    data class RemoteUpdate(
        val versionName: String,
        val changelog: String,
        val versions: List<RemoteUpdate> = emptyList(),
        val versionCode: Int = 0,
        val size: Long = 0L,
        val sha256: String = "",
    ) {
        val displayChangelog: String
            get() = changelog.ifBlank { "暂无更新日志" }
        val sizeText: String get() = formatBytes(size)
    }

    fun markStarted(nowMs: Long = System.currentTimeMillis()) {
        lastStartedAtMs = nowMs
    }

    fun cooldownLeftMs(nowMs: Long = System.currentTimeMillis()): Long {
        val last = lastStartedAtMs
        val left = (last + COOLDOWN_MS) - nowMs
        return left.coerceAtLeast(0)
    }

    suspend fun fetchLatestUpdate(): RemoteUpdate {
        check(enabled)
        val req = request(apk = false, key = BuildConfig.APP_UPDATE_KEY)
        return client.newCall(req).awaitBody { response ->
            checkStatus(response.code)
            val bytes = response.body?.readLimited(256 * 1024) ?: throw UnverifiedUpdateException()
            parseMetadata(bytes.toString(Charsets.UTF_8))
        }
    }

    private fun JSONObject.integer(name: String): Long = when (val value = opt(name)) {
        is Int -> value.toLong()
        is Long -> value
        else -> throw UnverifiedUpdateException()
    }

    internal fun parseMetadata(text: String): RemoteUpdate {
        val json = try {
            JSONObject(text)
        } catch (_: JSONException) {
            throw UnverifiedUpdateException()
        }
        val code = json.integer("versionCode")
        val size = json.integer("size")
        val name = json.opt("versionName") as? String ?: throw UnverifiedUpdateException()
        val digest = json.opt("sha256") as? String ?: throw UnverifiedUpdateException()
        if (json.opt("appId") != "bilideck" || json.opt("packageName") != PACKAGE ||
            json.opt("downloadPath") != APK_PATH || code !in 1L..2_100_000_000L ||
            !namePattern.matches(name) || size !in 1L..MAX_BYTES || !digestPattern.matches(digest)
        ) throw UnverifiedUpdateException()
        return RemoteUpdate(
            versionName = name,
            versionCode = code.toInt(),
            size = size,
            sha256 = digest.lowercase(Locale.ROOT),
            changelog = (json.opt("notes") as? String)?.trim()?.take(16_384).orEmpty(),
        )
    }

    fun isRemoteNewer(update: RemoteUpdate, currentCode: Int = BuildConfig.VERSION_CODE): Boolean =
        update.versionCode > currentCode

    internal data class PackageIdentity(
        val packageName: String,
        val versionName: String?,
        val versionCode: Long,
        val signers: Set<String>,
        val debuggable: Boolean,
    )

    internal fun verifyIdentity(installed: PackageIdentity, apk: PackageIdentity, update: RemoteUpdate) {
        if (installed.packageName != PACKAGE || apk.packageName != PACKAGE ||
            apk.versionCode != update.versionCode.toLong() || apk.versionCode <= installed.versionCode ||
            apk.versionName != update.versionName || installed.debuggable || apk.debuggable ||
            installed.signers.isEmpty() || installed.signers != apk.signers
        ) throw UnverifiedUpdateException()
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.identity(): PackageIdentity {
        // Both fields are requested because older Android archive parsers may omit SigningInfo.
        val modern = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) signingInfo?.apkContentsSigners else null
        val certificates = preferredSigners(modern.orEmpty().toList(), signatures.orEmpty().toList())
        val flags = applicationInfo?.flags ?: throw UnverifiedUpdateException()
        return PackageIdentity(
            packageName, versionName, PackageInfoCompat.getLongVersionCode(this),
            certificates.mapTo(hashSetOf()) { sha256().digest(it.toByteArray()).hex() },
            flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
        )
    }

    @Suppress("DEPRECATION")
    internal fun signatureQueryFlags(sdk: Int): Int =
        if (sdk >= 28) PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        else PackageManager.GET_SIGNATURES

    internal fun <T> preferredSigners(modern: List<T>, legacy: List<T>): List<T> =
        modern.ifEmpty { legacy }

    // Missing certificates still reject the APK. Compare complete signer sets.
    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    private fun verifyArchive(context: Context, file: File, update: RemoteUpdate) {
        val flags = signatureQueryFlags(Build.VERSION.SDK_INT)
        val manager = context.packageManager
        val installed = manager.getPackageInfo(context.packageName, flags)
        val apk = manager.getPackageArchiveInfo(file.absolutePath, flags) ?: throw UnverifiedUpdateException()
        verifyIdentity(installed.identity(), apk.identity(), update)
    }

    private fun sha256() = MessageDigest.getInstance("SHA-256")
    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }

    internal fun copyVerified(
        input: InputStream,
        output: OutputStream,
        update: RemoteUpdate,
        onProgress: (Progress.Downloading) -> Unit,
    ) {
        if (update.size !in 1L..MAX_BYTES || !digestPattern.matches(update.sha256)) throw UnverifiedUpdateException()
        val digest = sha256()
        val buffer = ByteArray(64 * 1024)
        var downloaded = 0L
        var lastEmit = 0L
        var windowStart = System.nanoTime()
        var windowBytes = 0L
        var bytesPerSecond = 0L
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            downloaded += count
            if (downloaded > update.size) throw UnverifiedUpdateException()
            digest.update(buffer, 0, count)
            output.write(buffer, 0, count)
            val now = System.nanoTime()
            windowBytes += count
            if (now - windowStart >= 1_000_000_000L) {
                bytesPerSecond = windowBytes * 1_000_000_000L / (now - windowStart)
                windowBytes = 0L
                windowStart = now
            }
            if (now - lastEmit >= 200_000_000L || downloaded == update.size) {
                lastEmit = now
                onProgress(Progress.Downloading(downloaded, update.size, bytesPerSecond))
            }
        }
        if (downloaded != update.size || !digest.digest().hex().equals(update.sha256, ignoreCase = true)) {
            throw UnverifiedUpdateException()
        }
    }

    // Cancellation or a denied installer prompt must not cost another download.
    // A cache hit still needs the same digest and package checks as a fresh file.
    internal suspend fun matchesCachedBytes(file: File, update: RemoteUpdate): Boolean {
        if (!file.isFile || file.length() != update.size) return false
        val caller = kotlin.coroutines.coroutineContext
        val discard = object : OutputStream() {
            override fun write(b: Int) = caller.ensureActive()
            override fun write(b: ByteArray, off: Int, len: Int) = caller.ensureActive()
        }
        return try {
            caller.ensureActive()
            file.inputStream().use { copyVerified(it, discard, update) {} }
            true
        } catch (_: UnverifiedUpdateException) {
            false
        } catch (_: IOException) {
            false // The system can evict cache entries during a read.
        }
    }

    internal class VerifiedApk internal constructor(val file: File)

    internal suspend fun downloadApkToCache(
        context: Context,
        update: RemoteUpdate,
        onProgress: (Progress) -> Unit,
    ): VerifiedApk = withContext(Dispatchers.IO) {
        check(enabled)
        if (!isRemoteNewer(update)) throw UnverifiedUpdateException()
        val req = request(apk = true, key = BuildConfig.APP_UPDATE_KEY)
        val dir = File(context.cacheDir, "test_update").apply { mkdirs() }
        val target = File(dir, "update.apk")
        if (target.isFile) {
            onProgress(Progress.Verifying)
            if (matchesCachedBytes(target, update)) {
                ensureActive()
                verifyArchive(context, target, update)
                ensureActive()
                return@withContext VerifiedApk(target)
            }
            ensureActive()
            target.delete()
        }
        // PackageManager must see an APK extension. Publish the completed file only after validation.
        val part = File.createTempFile("bilideck-", ".apk", dir)
        try {
            onProgress(Progress.Connecting)
            client.newCall(req).awaitBody { response ->
                checkStatus(response.code)
                val body = response.body ?: throw UnverifiedUpdateException()
                val length = body.contentLength()
                if (length >= 0 && length != update.size) throw UnverifiedUpdateException()
                FileOutputStream(part).use { output ->
                    copyVerified(body.byteStream(), output, update, onProgress)
                    output.fd.sync()
                }
            }
            ensureActive()
            onProgress(Progress.Verifying)
            verifyArchive(context, part, update)
            ensureActive()
            if (!part.renameTo(target)) throw IOException("Cannot prepare APK")
            VerifiedApk(target)
        } finally {
            part.delete()
        }
    }

    internal fun installApk(context: Context, apk: VerifiedApk) {
        check(enabled && context.packageName == PACKAGE)
        if (!hasUpdateKey) throw InvalidUpdateKeyException()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk.file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    private fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0)
        if (b < 1024) return "${b}B"
        val kb = b / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1fKB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1fMB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2fGB", gb)
    }

    // Historical Markdown notes are parsed locally and cannot produce a downloadable update.
    internal fun parseChangelog(raw: String): RemoteUpdate {
        val versions = parseChangelogVersions(raw)
        return versions.first().copy(versions = versions)
    }

    internal fun parseChangelogVersions(raw: String): List<RemoteUpdate> {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
        check(normalized.isNotBlank()) { "更新日志为空" }

        val lines = normalized.lines()
        val allHeadings =
            lines.withIndex()
                .mapNotNull { (index, line) ->
                    parseVersionHeading(line)?.let { heading -> index to heading }
                }
        check(allHeadings.isNotEmpty()) { "未找到版本标题" }

        val versionLevel = allHeadings.first().second.level
        val headings = allHeadings.filter { (_, heading) -> heading.level == versionLevel }
        return headings.mapIndexed { index, (headingIndex, heading) ->
            val nextHeadingIndex = headings.getOrNull(index + 1)?.first ?: lines.size
            val sectionLines =
                lines.subList(headingIndex + 1, nextHeadingIndex)
                    .dropLastWhile { it.isBlank() }
            val changelog =
                sectionLines
                    .joinToString("\n")
                    .trim()

            RemoteUpdate(
                versionName = heading.versionName,
                changelog = changelog,
            )
        }
    }

    private data class VersionHeading(
        val level: Int,
        val versionName: String,
    )

    private fun parseVersionHeading(line: String): VersionHeading? {
        val trimmed = line.trim()
        val match = Regex("""^(#{1,6})\s+\[?v?([0-9]+(?:\.[0-9]+)*(?:[-+][A-Za-z0-9_.-]+)?)\]?(?:\s+.*)?$""").matchEntire(trimmed)
            ?: return null
        val level = match.groupValues[1].length
        val versionName = match.groupValues[2].trim()
        return VersionHeading(level = level, versionName = versionName)
    }
}
