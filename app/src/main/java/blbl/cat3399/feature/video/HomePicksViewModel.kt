package blbl.cat3399.feature.video

import androidx.lifecycle.ViewModel

/** Keep the two local queues while ViewPager recycles offscreen fragments. No activity, view or feed is retained. */
internal class HomePicksViewModel : ViewModel() {
    private val pages = mutableMapOf<String, HomePicks>()

    fun forPage(key: String): HomePicks = pages.getOrPut(key) { HomePicks() }
}
