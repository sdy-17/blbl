package blbl.cat3399.core.tv

import android.os.Build
import android.view.KeyEvent

object RemoteKeys {
    fun isRefreshKey(keyCode: Int): Boolean {
        return keyCode == KeyEvent.KEYCODE_F5 || keyCode == KeyEvent.KEYCODE_MENU ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && keyCode == KeyEvent.KEYCODE_REFRESH)
    }
}
