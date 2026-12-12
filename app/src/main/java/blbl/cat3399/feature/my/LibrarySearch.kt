package blbl.cat3399.feature.my

import android.content.Context
import blbl.cat3399.R
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup

internal fun librarySearch(
    context: Context,
    title: String,
    current: String,
    hint: String,
    onChange: (String) -> Unit,
) {
    AppPopup.input(
        context = context,
        title = title,
        initial = current,
        hint = hint,
        positiveText = context.getString(R.string.library_search),
        neutralText = if (current.isNotBlank()) context.getString(R.string.library_clear) else null,
        onNeutral = { onChange("") },
        validate = {
            val valid = it.trim().length <= 80
            if (!valid) AppToast.show(context, context.getString(R.string.library_query_limit))
            valid
        },
        onPositive = { onChange(it.trim()) },
    )
}
