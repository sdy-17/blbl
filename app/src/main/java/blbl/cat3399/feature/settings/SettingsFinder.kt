package blbl.cat3399.feature.settings

import android.content.Context
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import blbl.cat3399.R
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupHandle
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.core.ui.userScaledContext
import blbl.cat3399.databinding.DialogSettingsFinderBinding

internal data class SettingsTarget(
    val sectionIndex: Int,
    val section: String,
    val id: SettingId,
    val title: String,
)

internal class SettingsFinder(private val targets: List<SettingsTarget>) {
    private val byId = targets.associateBy { it.id }
    private val frequent =
        listOf(
            SettingId.PlayerPreferredQn,
            SettingId.PlayerSpeed,
            SettingId.SubtitleEnabledDefault,
            SettingId.DanmakuEnabled,
            SettingId.UiScaleFactor,
            SettingId.ThemePreset,
            SettingId.PerformanceMode,
            SettingId.RecommendationRules,
            SettingId.PrivateViewing,
            SettingId.PlayerEngineKind,
            SettingId.PlayerCustomShortcuts,
            SettingId.ClearCache,
        ).mapNotNull(byId::get)

    fun find(query: String): List<SettingsTarget> {
        val text = query.trim()
        if (text.isEmpty()) return frequent
        val words = text.split(whitespace)
        return targets.filter { target ->
            words.all { word ->
                target.title.contains(word, ignoreCase = true) ||
                    target.section.contains(word, ignoreCase = true) ||
                    target.id.key.contains(word, ignoreCase = true)
            }
        }.sortedBy { !it.title.contains(text, ignoreCase = true) }
    }

    fun show(activity: SettingsActivity, onPick: (SettingsTarget) -> Unit) {
        var picked: SettingsTarget? = null
        var popup: PopupHandle? = null
        val dialog = DialogSettingsFinderBinding.inflate(LayoutInflater.from(activity.userScaledContext()))
        val results = dialog.recyclerResults
        val adapter = SettingsEntryAdapter { entry ->
            if (picked == null) {
                picked = byId[entry.id]
                popup?.dismiss()
            }
        }
        results.layoutManager = LinearLayoutManager(results.context)
        results.itemAnimator = null
        results.adapter = adapter

        fun refresh(query: String) {
            val matches = find(query)
            val rows = matches.map { SettingEntry(it.id, it.title, it.section, null) }
            if (adapter.submit(rows) && rows.isNotEmpty()) results.scrollToPosition(0)
            results.isVisible = rows.isNotEmpty()
            dialog.tvSummary.text =
                when {
                    rows.isEmpty() -> activity.getString(R.string.settings_find_empty)
                    query.isBlank() -> activity.getString(R.string.settings_find_frequent)
                    else -> activity.getString(R.string.settings_count, rows.size)
                }
        }

        fun focusResults(): Boolean {
            if (adapter.itemCount == 0) return false
            return results.requestFocusAdapterPositionReliable(
                position = 0,
                smoothScroll = false,
                isAlive = { popup?.isShowing == true && picked == null },
                onFocused = {
                    val ime = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    ime?.hideSoftInputFromWindow(dialog.query.windowToken, 0)
                },
            )
        }

        refresh("")
        dialog.query.doAfterTextChanged { refresh(it?.toString().orEmpty()) }
        dialog.query.setOnEditorActionListener { _, action, _ ->
            action == EditorInfo.IME_ACTION_SEARCH && focusResults()
        }
        dialog.query.setOnKeyListener { _, key, event ->
            key == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN && focusResults()
        }
        popup =
            AppPopup.custom(
                context = activity,
                title = activity.getString(R.string.settings_find_title),
                actions = emptyList(),
                autoFocus = false,
                onModalAttached = { results.post { focusResults() } },
                onRestoreFocus = {
                    val target = picked
                    if (target != null) onPick(target)
                    target != null
                },
                content = { dialog.root },
            )
    }

    private companion object {
        val whitespace = Regex("\\s+")
    }
}
