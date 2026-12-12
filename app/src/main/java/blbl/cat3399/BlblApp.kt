package blbl.cat3399

import android.app.Application
import android.os.Build
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.image.ImageLoader
import blbl.cat3399.core.log.CrashTracker
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.net.WebCookieMaintainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BlblApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        instance = this
        AppLog.init(this)
        CrashTracker.install(this)
        AppLog.i(
            "Startup",
            "app=${BuildConfig.VERSION_NAME} api=${Build.VERSION.SDK_INT} device=${Build.MANUFACTURER} ${Build.MODEL} abi=${Build.SUPPORTED_ABIS.firstOrNull().orEmpty()}",
        )
        AppLog.i("BlblApp", "onCreate")
        BiliClient.init(this)
        appScope.launch {
            runCatching { WebCookieMaintainer.ensureDailyMaintenance() }
                .onFailure { AppLog.w("BlblApp", "daily maintenance failed", it) }
        }
        // Only a danmaku batch with a possible emote token needs the reply panel.
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Background pressure must promptly yield cached bitmaps. When only the UI
        // is hidden keep half for a quick return to the previous grid.
        if (level > 0) {
            @Suppress("DEPRECATION") // Older TVs can signal foreground pressure separately from UI_HIDDEN.
            val evict = level == TRIM_MEMORY_RUNNING_CRITICAL || level > TRIM_MEMORY_UI_HIDDEN
            ImageLoader.trimMemory(background = evict)
            blbl.cat3399.core.emote.EmoteBitmapLoader.trimMemory(background = evict)
        }
    }

    companion object {
        @JvmStatic
        lateinit var instance: BlblApp
            private set

        fun launchIo(block: suspend CoroutineScope.() -> Unit) {
            instance.appScope.launch(block = block)
        }
    }
}
