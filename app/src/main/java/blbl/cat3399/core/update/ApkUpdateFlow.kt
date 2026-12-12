package blbl.cat3399.core.update

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import blbl.cat3399.BuildConfig
import blbl.cat3399.R
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupAction
import blbl.cat3399.core.ui.popup.PopupActionRole
import blbl.cat3399.core.ui.popup.PopupHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

object ApkUpdateFlow {
    private var activeJob: Job? = null
    private val changelogLink = Regex("""(?i)(?:https?://|www\.)[^\s)）<>]+""")

    fun showUpdatePrompt(
        activity: ComponentActivity,
        update: ApkUpdater.RemoteUpdate,
        onSkipVersion: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
        onUpdate: (ApkUpdater.RemoteUpdate) -> Unit,
    ): PopupHandle? {
        if (!ApkUpdater.enabled || !ApkUpdater.hasUpdateKey || !ApkUpdater.isRemoteNewer(update)) return null
        val skipLabel = activity.getString(R.string.update_skip, update.versionName.removePrefix("v").removePrefix("V"))
        return AppPopup.custom(
            context = activity,
            title = activity.getString(R.string.update_new_version, update.versionName) + " · " + update.sizeText,
            cancelable = true,
            actions = listOf(
                PopupAction(role = PopupActionRole.NEGATIVE, text = activity.getString(R.string.update_defer)),
                PopupAction(role = PopupActionRole.NEUTRAL, text = skipLabel) {
                    BiliClient.prefs.autoUpdateIgnoredVersionName = update.versionCode.toString()
                    onSkipVersion?.invoke()
                },
                PopupAction(role = PopupActionRole.POSITIVE, text = activity.getString(R.string.update_install_selected)) {
                    onUpdate(update)
                },
            ),
            preferredActionRole = PopupActionRole.NEGATIVE,
            onDismiss = onDismiss,
        ) { dialogContext ->
            val scroll = ScrollView(dialogContext).apply {
                isFocusable = true
                isVerticalScrollBarEnabled = true
                isFocusableInTouchMode = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            }
            val tv = LayoutInflater.from(dialogContext)
                .inflate(R.layout.view_popup_message, scroll, false) as TextView
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            tv.setLineSpacing(0f, 1.15f)
            tv.text = changelogLink.replace(update.displayChangelog) { activity.getString(R.string.update_link_placeholder) }
            scroll.addView(tv)
            scroll
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
    private fun showInstallPermissionHelp(activity: ComponentActivity) {
        AppPopup.confirm(
            context = activity,
            title = activity.getString(R.string.update_permission_title),
            message = activity.getString(R.string.update_permission_hint),
            positiveText = activity.getString(R.string.update_permission_settings),
            negativeText = activity.getString(R.string.update_defer),
            preferCancel = true,
            onPositive = {
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName))
                try {
                    activity.startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    AppToast.showLong(activity, activity.getString(R.string.update_access_denied))
                } catch (_: SecurityException) {
                    AppToast.showLong(activity, activity.getString(R.string.update_access_denied))
                }
            },
        )
    }

    /** Called only from the positive action of the version prompt. */
    fun startDownloadAndInstall(
        activity: ComponentActivity,
        update: ApkUpdater.RemoteUpdate,
        onInvalidUpdate: () -> Unit = {},
    ): Job? {
        if (!ApkUpdater.enabled) return null
        if (!ApkUpdater.hasUpdateKey) {
            AppToast.show(activity, activity.getString(R.string.update_key_invalid))
            return null
        }
        if (!ApkUpdater.isRemoteNewer(update)) {
            AppToast.show(activity, activity.getString(R.string.update_current, BuildConfig.VERSION_NAME))
            return null
        }
        if (activeJob?.isActive == true) {
            AppToast.show(activity, activity.getString(R.string.update_busy))
            return null
        }

        val now = System.currentTimeMillis()
        val cooldownLeftMs = ApkUpdater.cooldownLeftMs(now)
        if (cooldownLeftMs > 0) {
            AppToast.show(activity, activity.getString(R.string.update_wait, (cooldownLeftMs + 999L) / 1000L))
            return null
        }

        val popup = AppPopup.progress(
            context = activity,
            title = activity.getString(R.string.update_download),
            status = activity.getString(R.string.update_preparing, update.versionName),
            negativeText = activity.getString(R.string.action_cancel),
            cancelable = false,
            onNegative = { activeJob?.cancel() },
        ) ?: return null

        val job = activity.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                ApkUpdater.markStarted(now)
                val apk = ApkUpdater.downloadApkToCache(activity, update) { state ->
                    // Download callbacks run on the transport worker. Never update controls there.
                    launch(Dispatchers.Main.immediate) progress@{
                        if (!popup.isShowing) return@progress
                        when (state) {
                            ApkUpdater.Progress.Verifying -> {
                                popup.updateProgress(null)
                                popup.updateStatus(activity.getString(R.string.update_verifying))
                            }
                            ApkUpdater.Progress.Connecting -> {
                                popup.updateProgress(null)
                                popup.updateStatus(activity.getString(R.string.update_connecting))
                            }
                            is ApkUpdater.Progress.Downloading -> {
                                val percent = state.percent
                                popup.updateProgress(percent)
                                val message = if (percent != null) {
                                    activity.getString(R.string.update_progress, percent, state.hint)
                                } else activity.getString(R.string.update_progress_unknown, state.hint)
                                popup.updateStatus(message)
                            }
                        }
                    }
                }
                activity.lifecycle.withResumed {
                    popup.updateStatus(activity.getString(R.string.update_installing))
                    popup.dismiss()
                    try {
                        ApkUpdater.installApk(activity, apk)
                    } catch (denied: SecurityException) {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity.packageManager.canRequestPackageInstalls()) {
                            throw denied
                        }
                        showInstallPermissionHelp(activity)
                    }
                }
            } catch (cancelled: CancellationException) {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    AppToast.show(activity, activity.getString(R.string.update_cancelled))
                }
                throw cancelled
            } catch (error: Exception) {
                if (!isActive) return@launch
                AppLog.w("Update", "update failed error=${error.javaClass.simpleName}")
                if (error is ApkUpdater.UnverifiedUpdateException || error is ApkUpdater.NoPublishedReleaseException) {
                    onInvalidUpdate()
                }
                val message = when (error) {
                    is ApkUpdater.NoPublishedReleaseException -> R.string.update_not_published
                    is ApkUpdater.InvalidUpdateKeyException -> R.string.update_key_invalid
                    is ApkUpdater.UnverifiedUpdateException -> R.string.update_unverified
                    is ActivityNotFoundException -> R.string.update_installer_missing
                    is SecurityException -> R.string.update_access_denied
                    else -> R.string.update_failed
                }
                AppToast.showLong(activity, activity.getString(message))
            } finally {
                if (popup.isShowing) popup.dismiss()
                if (activeJob === coroutineContext[Job]) activeJob = null
            }
        }
        activeJob = job
        job.start()
        return job
    }
}
