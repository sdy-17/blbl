package blbl.cat3399.feature.player.engine

import android.content.Context
import android.os.Build
import android.os.Process
import blbl.cat3399.core.log.AppLog
import dalvik.system.BaseDexClassLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tv.danmaku.ijk.media.player.IjkLibLoader
import tv.danmaku.ijk.media.player.IjkMediaPlayer

/**
 * BiliDeck ships the Java bindings and matching native kernel together in one signed APK.
 * Upstream AAR: cat3399/ijkplayer, based on debugly/ijkplayer and bilibili/ijkplayer.
 * Never load a previously downloaded file from the application's writable directories.
 */
internal object IjkPlayerPlugin {
    enum class InstallStatus { Unsupported, Installed }

    private const val LIBRARY = "ijkplayer"

    private val libraryPath: String? by lazy {
        try {
            val appLoader = IjkPlayerPlugin::class.java.classLoader as? BaseDexClassLoader
            appLoader?.findLibrary(LIBRARY)
        } catch (failure: SecurityException) {
            AppLog.w("IjkPlugin", "Bundled library lookup denied", failure)
            null
        }
    }

    private val loader = IjkLibLoader { name ->
        check(name == LIBRARY) { "Unexpected IjkPlayer dependency" }
        System.loadLibrary(LIBRARY)
    }

    // Native libraries remain loaded until process exit. Avoid repeating a failed link on every play.
    private val verified = lazy {
        try {
            IjkMediaPlayer.loadLibrariesOnce(loader)
            // Static JNI call, no decoder, network, player instance or audio output.
            check(!IjkMediaPlayer.getColorFormatName(19 /* COLOR_FormatYUV420Planar */).isNullOrBlank())
            true
        } catch (failure: LinkageError) {
            AppLog.w("IjkPlugin", "Bundled IjkPlayer could not be linked", failure)
            false
        } catch (failure: RuntimeException) {
            AppLog.w("IjkPlugin", "Bundled IjkPlayer could not be initialized", failure)
            false
        }
    }

    private fun bundledAbi(context: Context): String? {
        val info = context.applicationInfo
        val abis = when {
            Build.VERSION.SDK_INT < 23 -> Build.SUPPORTED_ABIS
            Process.is64Bit() -> Build.SUPPORTED_64_BIT_ABIS
            else -> Build.SUPPORTED_32_BIT_ABIS
        }
        return resolveBundledIjkAbi(libraryPath, info.nativeLibraryDir, info.sourceDir, info.splitSourceDirs, abis)
    }

    /** Settings can inspect the package without loading native code. */
    fun status(context: Context): InstallStatus =
        if ((verified.isInitialized() && !verified.value) || bundledAbi(context) == null) {
            InstallStatus.Unsupported
        } else {
            InstallStatus.Installed
        }

    private fun verifiedAbi(context: Context): String? = bundledAbi(context)?.takeIf { verified.value }

    suspend fun verifyBundledKernel(context: Context): String? =
        withContext(Dispatchers.IO) { verifiedAbi(context) }

    /** Actual engine selection must fail over to ExoPlayer before constructing an unusable player. */
    fun isInstalled(context: Context): Boolean = verifiedAbi(context) != null

    fun libLoaderOrNull(context: Context): IjkLibLoader? = loader.takeIf { isInstalled(context) }
}

/** Supports extracted libraries and direct loading from the base or ABI split APK. */
internal fun resolveBundledIjkAbi(
    path: String?,
    nativeDir: String?,
    baseApk: String?,
    splitApks: Array<String>?,
    processAbis: Array<String>,
): String? {
    if (path == null) return null
    val extracted = !nativeDir.isNullOrBlank() && path == "$nativeDir/libijkplayer.so"
    val arch = when (val name = nativeDir?.substringAfterLast('/')) {
        "arm64", "arm", "x86", "x86_64" -> name
        else -> null
    }
    for (abi in processAbis) {
        val instructionSet = when (abi) {
            "arm64-v8a" -> "arm64"
            "armeabi-v7a" -> "arm"
            "x86", "x86_64" -> abi
            else -> continue
        }
        if (extracted) {
            // Android 5 can list both bitnesses even when this process is 32-bit.
            if (arch == null || arch == instructionSet) return abi
        } else {
            val suffix = "!/lib/$abi/libijkplayer.so"
            if (path.endsWith(suffix)) {
                val apk = path.removeSuffix(suffix)
                if (apk.isNotEmpty() && (apk == baseApk || splitApks?.contains(apk) == true)) return abi
            }
        }
    }
    return null
}
