package blbl.cat3399.core.ui

import android.content.Context
import blbl.cat3399.core.ui.popup.AppPopup

/**
 * Pure helpers & TV-remote-friendly dialog for toggling visibility and reordering top tabs.
 */
object OrderedVisibleTabs {
    fun <T> resolve(
        all: List<T>,
        selectedKeys: List<String>,
        fallback: List<T> = all,
        keyOf: (T) -> String,
    ): List<T> {
        if (selectedKeys.isEmpty()) return all
        val byKey = all.associateBy(keyOf)
        val out = ArrayList<T>(selectedKeys.size)
        val seen = HashSet<String>(selectedKeys.size * 2)
        for (raw in selectedKeys) {
            val key = raw.trim()
            if (key.isBlank() || !seen.add(key)) continue
            byKey[key]?.let { out.add(it) }
        }
        return out.ifEmpty { fallback }
    }

    fun effectiveVisibleKeys(
        allKeys: List<String>,
        selectedKeys: List<String>,
    ): List<String> {
        if (allKeys.isEmpty()) return emptyList()
        if (selectedKeys.isEmpty()) return allKeys
        val valid = allKeys.toSet()
        val out = ArrayList<String>(selectedKeys.size)
        val seen = HashSet<String>(selectedKeys.size * 2)
        for (raw in selectedKeys) {
            val key = raw.trim()
            if (key in valid && seen.add(key)) {
                out.add(key)
            }
        }
        return out.ifEmpty { allKeys }
    }

    fun move(
        visibleKeys: List<String>,
        key: String,
        targetIndex: Int,
    ): List<String> {
        val fromIndex = visibleKeys.indexOf(key)
        if (fromIndex < 0) return visibleKeys
        val clampedTarget = targetIndex.coerceIn(0, visibleKeys.lastIndex)
        if (fromIndex == clampedTarget) return visibleKeys
        val next = visibleKeys.toMutableList()
        val moved = next.removeAt(fromIndex)
        next.add(clampedTarget, moved)
        return next
    }

    fun hide(
        visibleKeys: List<String>,
        key: String,
    ): List<String>? {
        if (visibleKeys.size <= 1) return null
        if (key !in visibleKeys) return visibleKeys
        return visibleKeys.filterNot { it == key }
    }

    fun show(
        visibleKeys: List<String>,
        key: String,
    ): List<String> {
        if (key in visibleKeys) return visibleKeys
        return visibleKeys + key
    }

    private sealed class ManagerRow(val label: String, val key: String?) {
        class VisibleTab(val tabKey: String, val index: Int, label: String) : ManagerRow(label, tabKey)
        class HiddenTab(val tabKey: String, label: String) : ManagerRow(label, tabKey)
        class ResetDefault(label: String) : ManagerRow(label, null)
    }

    fun showManagerDialog(
        context: Context,
        title: String,
        options: List<Pair<String, String>>,
        loadSelectedKeys: () -> List<String>,
        saveSelectedKeys: (List<String>) -> Unit,
        onDismiss: () -> Unit = {},
    ) {
        val allKeys = options.map { it.first }
        val labelByKey = options.toMap()

        fun saveAndNormalize(nextVisible: List<String>) {
            val normalized = if (nextVisible == allKeys) emptyList() else nextVisible
            saveSelectedKeys(normalized)
        }

        fun openManager(focusKey: String? = null) {
            val visibleKeys = effectiveVisibleKeys(allKeys, loadSelectedKeys())
            val visibleSet = visibleKeys.toSet()
            val hiddenKeys = allKeys.filterNot { it in visibleSet }
            val isDefault = visibleKeys == allKeys

            val rows =
                buildList<ManagerRow> {
                    visibleKeys.forEachIndexed { idx, key ->
                        val name = labelByKey[key] ?: key
                        add(ManagerRow.VisibleTab(tabKey = key, index = idx, label = "${idx + 1}. $name"))
                    }
                    hiddenKeys.forEach { key ->
                        val name = labelByKey[key] ?: key
                        add(ManagerRow.HiddenTab(tabKey = key, label = "（已隐藏）$name"))
                    }
                    if (!isDefault) {
                        add(ManagerRow.ResetDefault("恢复默认显示与顺序"))
                    }
                }

            val checkedIndex =
                focusKey?.let { fk -> rows.indexOfFirst { it.key == fk }.takeIf { it >= 0 } } ?: 0
            var forward = false

            AppPopup.singleChoice(
                context = context,
                title = title,
                items = rows.map { it.label },
                checkedIndex = checkedIndex,
                onDismiss = {
                    if (!forward) onDismiss()
                },
            ) { which, _ ->
                val picked = rows.getOrNull(which) ?: return@singleChoice
                forward = true
                when (picked) {
                    is ManagerRow.HiddenTab -> {
                        val next = show(visibleKeys, picked.tabKey)
                        saveAndNormalize(next)
                        openManager(focusKey = picked.tabKey)
                    }

                    is ManagerRow.ResetDefault -> {
                        saveSelectedKeys(emptyList())
                        openManager(focusKey = allKeys.firstOrNull())
                    }

                    is ManagerRow.VisibleTab -> {
                        val tabName = labelByKey[picked.tabKey] ?: picked.tabKey
                        val actions =
                            buildList<Pair<String, () -> Unit>> {
                                if (picked.index > 0) {
                                    add("上移" to {
                                        saveAndNormalize(move(visibleKeys, picked.tabKey, picked.index - 1))
                                        openManager(focusKey = picked.tabKey)
                                    })
                                    add("置顶" to {
                                        saveAndNormalize(move(visibleKeys, picked.tabKey, 0))
                                        openManager(focusKey = picked.tabKey)
                                    })
                                }
                                if (picked.index < visibleKeys.lastIndex) {
                                    add("下移" to {
                                        saveAndNormalize(move(visibleKeys, picked.tabKey, picked.index + 1))
                                        openManager(focusKey = picked.tabKey)
                                    })
                                }
                                if (visibleKeys.size > 1) {
                                    add("隐藏此页面" to {
                                        val next = hide(visibleKeys, picked.tabKey) ?: visibleKeys
                                        saveAndNormalize(next)
                                        openManager(focusKey = picked.tabKey)
                                    })
                                }
                            }
                        if (actions.isEmpty()) {
                            AppToast.show(context, "至少保留一个显示页面")
                            openManager(focusKey = picked.tabKey)
                            return@singleChoice
                        }
                        var actionForwarded = false
                        AppPopup.singleChoice(
                            context = context,
                            title = "$tabName（第 ${picked.index + 1} 项）",
                            items = actions.map { it.first },
                            checkedIndex = 0,
                            onDismiss = {
                                if (!actionForwarded) openManager(focusKey = picked.tabKey)
                            },
                        ) { actionIdx, _ ->
                            val action = actions.getOrNull(actionIdx)
                            if (action != null) {
                                actionForwarded = true
                                action.second()
                            }
                        }
                    }
                }
            }
        }

        openManager()
    }
}
