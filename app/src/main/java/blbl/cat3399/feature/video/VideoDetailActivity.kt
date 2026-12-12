package blbl.cat3399.feature.video

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import blbl.cat3399.R
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.api.video.VideoDetail
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.model.VideoTag
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.ActivityStackLimiter
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.BaseActivity
import blbl.cat3399.core.ui.GridSpanPolicy
import blbl.cat3399.core.ui.Immersive
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.core.ui.smoothScrollToPositionStart
import blbl.cat3399.core.util.parseBangumiRedirectUrl
import blbl.cat3399.core.util.Format
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupHandle
import blbl.cat3399.core.ui.popup.PopupHost
import blbl.cat3399.core.ui.popup.PopupModalSizing
import blbl.cat3399.databinding.ActivityVideoDetailBinding
import blbl.cat3399.databinding.IncludeVideoCommentImageViewerContentBinding
import blbl.cat3399.databinding.IncludeVideoCommentsPanelContentBinding
import blbl.cat3399.databinding.ViewVideoCommentsPopupBinding
import blbl.cat3399.feature.following.UpDetailActivity
import blbl.cat3399.feature.my.BangumiDetailActivity
import blbl.cat3399.feature.player.ArchiveTripleActionState
import blbl.cat3399.feature.player.PlaybackDetailHandoff
import blbl.cat3399.feature.player.BookmarkStore
import blbl.cat3399.feature.player.PlayerActivity
import blbl.cat3399.feature.player.PlayerPlaylistContinuation
import blbl.cat3399.feature.player.PlayerPlaylistItem
import blbl.cat3399.feature.player.PlayerPlaylistStore
import blbl.cat3399.feature.player.VideoCardPlaylistPage
import blbl.cat3399.feature.player.resolveCurrentVodDurationMsFromDetail
import blbl.cat3399.feature.player.buildFreshVideoCardPlaylistContinuation
import blbl.cat3399.feature.player.executeArchiveTripleAction
import blbl.cat3399.feature.player.parseMultiPagePlaylistFromDetailWithUiCards
import blbl.cat3399.feature.player.parseVideoCardsToPlaylistParsed
import blbl.cat3399.feature.player.parseUgcSeasonPlaylistFromDetailWithUiCards
import blbl.cat3399.feature.tag.TagDetailActivity
import blbl.cat3399.feature.video.comment.VideoCommentImageViewerController
import blbl.cat3399.feature.video.comment.VideoCommentImageViewerViews
import blbl.cat3399.feature.video.comment.VideoCommentsPanelController
import blbl.cat3399.feature.video.comment.VideoCommentsPanelViews
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class VideoDetailActivity : BaseActivity() {
    private lateinit var binding: ActivityVideoDetailBinding

    private lateinit var headerAdapter: VideoDetailHeaderAdapter
    private lateinit var recommendAdapter: VideoCardAdapter
    private var recommendationCandidates: List<VideoCard> = emptyList()
    private lateinit var concatAdapter: ConcatAdapter

    private var loadJob: Job? = null
    private var requestToken: Int = 0
    private var detailReady = false
    private var relatedLoading = false
    private var relatedFailed = false
    private var playback = VideoDetailPlayback()
    private var initialCardProgress: VideoDetailCardProgress? = null
    private var watchProfile: String? = null
    private var multiPage = false
    private var watchJob: Job? = null
    private var watchLaterJob: Job? = null
    private var addedForProfile: String? = null
    private var handledKey: Int? = null

    private var bvid: String = ""
    private var cid: Long? = null
    private var aid: Long? = null

    private var ownerMid: Long? = null
    private var ownerName: String? = null
    private var ownerAvatar: String? = null
    private var coverUrl: String? = null
    private var title: String? = null
    private var desc: String? = null
    private var metaText: String? = null
    private var tabName: String? = null
    private var tabId: Int? = null
    private var tags: List<VideoTag> = emptyList()

    private var playlistToken: String? = null
    private var playlistIndex: Int? = null

    private var currentParts: List<PlayerPlaylistItem> = emptyList()
    private var currentPartsUiCards: List<blbl.cat3399.core.model.VideoCard> = emptyList()
    private var partsOrderReversed: Boolean = false
    private var currentUgcSeasonTitle: String? = null
    private var currentUgcSeasonItems: List<PlayerPlaylistItem> = emptyList()
    private var currentUgcSeasonUiCards: List<blbl.cat3399.core.model.VideoCard> = emptyList()
    private var currentUgcSeasonIndex: Int? = null
    private var currentUgcSeasonId: Long? = null
    private var currentUgcSeasonOwnerMid: Long? = null
    private var seasonOrderReversed: Boolean = false

    private var actionLiked: Boolean = false
    private var actionCoinCount: Int = 0
    private var actionFavored: Boolean = false
    private var likeActionJob: Job? = null
    private var coinActionJob: Job? = null
    private var favDialogJob: Job? = null
    private var favApplyJob: Job? = null
    private var tripleActionJob: Job? = null
    private var socialStateFetchJob: Job? = null
    private var socialStateFetchToken: Int = 0
    private var commentsPopupHandle: PopupHandle? = null
    private var commentsPopupController: VideoCommentsPanelController? = null
    private var commentsPopupImageViewerController: VideoCommentImageViewerController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ActivityStackLimiter.register(group = ACTIVITY_STACK_GROUP, activity = this, maxDepth = ACTIVITY_STACK_MAX_DEPTH)

        bvid = intent.getStringExtra(EXTRA_BVID).orEmpty().trim()
        cid = intent.getLongExtra(EXTRA_CID, -1L).takeIf { it > 0L }
        aid = intent.getLongExtra(EXTRA_AID, -1L).takeIf { it > 0L }
        playlistToken = intent.getStringExtra(EXTRA_PLAYLIST_TOKEN)?.trim()?.takeIf { it.isNotBlank() }
        playlistToken?.let(PlayerPlaylistStore::acquire)
        playlistIndex = intent.getIntExtra(EXTRA_PLAYLIST_INDEX, -1).takeIf { it >= 0 }

        title = intent.getStringExtra(EXTRA_TITLE)?.trim()?.takeIf { it.isNotBlank() }
        coverUrl = intent.getStringExtra(EXTRA_COVER_URL)?.trim()?.takeIf { it.isNotBlank() }
        ownerName = intent.getStringExtra(EXTRA_OWNER_NAME)?.trim()?.takeIf { it.isNotBlank() }
        ownerAvatar = intent.getStringExtra(EXTRA_OWNER_AVATAR)?.trim()?.takeIf { it.isNotBlank() }
        ownerMid = intent.getLongExtra(EXTRA_OWNER_MID, -1L).takeIf { it > 0L }
        if (savedInstanceState == null) {
            initialCardProgress = intent.getStringExtra(EXTRA_CARD_PROFILE)?.let { profile ->
                VideoDetailCardProgress(profile, cid, intent.getLongExtra(EXTRA_CARD_PROGRESS_SEC, -1L))
            }
        }

        if (bvid.isBlank() && aid == null) {
            AppToast.show(this, getString(R.string.video_card_action_missing_video_id))
            finish()
            return
        }

        initUi()
        load()
    }

    override fun onResume() {
        super.onResume()
        Immersive.apply(this, BiliClient.prefs.fullscreenEnabled)
        if (!detailReady) return
        headerAdapter.invalidateSizing()
        recommendAdapter.invalidateSizing()
        refreshVisibleRecommendations()
        refreshWatchState()
        // The user may have removed the video in another screen.
        addedForProfile = null
        renderWatchLater()
    }

    override fun onStop() {
        handledKey = null
        watchJob?.cancel()
        super.onStop()
    }

    override fun onDestroy() {
        playlistToken?.let { PlayerPlaylistStore.release(it, transferring = isChangingConfigurations) }
        requestToken++
        loadJob?.cancel()
        watchJob?.cancel()
        watchLaterJob?.cancel()
        commentsPopupHandle?.dismiss()
        commentsPopupController?.release()
        commentsPopupHandle = null
        commentsPopupController = null
        commentsPopupImageViewerController = null
        ActivityStackLimiter.unregister(group = ACTIVITY_STACK_GROUP, activity = this)
        super.onDestroy()
    }

    private fun showLoadStatus(failed: Boolean) {
        binding.swipeRefresh.isVisible = false
        binding.detailStatus.isVisible = true
        binding.loadingIndicator.isVisible = !failed
        binding.tvStatus.setText(if (failed) R.string.detail_unavailable else R.string.detail_loading)
        binding.tvRetryHint.isVisible = failed
        binding.btnRetry.isVisible = failed
        if (failed) binding.btnRetry.requestFocus()
    }

    private fun initUi() {
        binding = ActivityVideoDetailBinding.inflate(layoutInflater.cloneInUserScale(this))
        setContentView(binding.root)
        Immersive.apply(this, BiliClient.prefs.fullscreenEnabled)

        binding.btnBack.setOnClickListener { finish() }
        binding.tvHeading.isVisible = true
        binding.btnRetry.setOnClickListener { load() }
        binding.btnRefresh.setOnClickListener { load() }
        binding.btnWatchLater.setOnClickListener { addToWatchLater() }
        binding.btnQuick.setOnClickListener { showQuickMenu() }

        headerAdapter =
            VideoDetailHeaderAdapter(
                onPlayClick = { playCurrentFromHeader() },
                onUpClick = { openUpDetail() },
                onTabClick = { tab -> openRegionTab(tab) },
                onTagClick = { tag -> onVideoTagClick(tag) },
                onLikeClick = { onLikeButtonClicked() },
                onLikeLongPress = { onLikeButtonLongPressed() },
                onCoinClick = { onCoinButtonClicked() },
                onFavClick = { onFavButtonClicked() },
                onCommentsClick = { openCommentsPopup() },
                onSecondaryClick = { /* video detail has no secondary action yet */ },
                onUpCardFocused = { smoothScrollHeaderToTop() },
                onPartsOrderClick = {
                    partsOrderReversed = !partsOrderReversed
                    applyHeader()
                },
                onSeasonOrderClick = {
                    seasonOrderReversed = !seasonOrderReversed
                    applyHeader()
                },
                onPartCardClick = { card, _ -> playPartByUiCard(card) },
                onSeasonCardClick = { card, _ -> playSeasonByUiCard(card) },
            )

        recommendAdapter =
            VideoCardAdapter(
                onClick = { card, pos ->
                    val nextBvid = card.bvid.trim()
                    if (nextBvid.isBlank()) return@VideoCardAdapter
                    openRecommendDetail(pos)
                },
                actionDelegate =
                    VideoCardActionController(
                        context = this,
                        scope = lifecycleScope,
                        dismissBehavior = VideoCardDismissBehavior.LocalNotInterested,
                        onOpenDetail = { _, pos -> openRecommendDetail(pos) },
                        onOpenUp = { card -> openUpDetailForCard(card) },
                        onCardRemoved = { stableKey -> removeRecommendCardAndRestoreFocus(stableKey) },
                        onRecommendationRulesChanged = { position -> refreshVisibleRecommendations(position) },
                    ),
            )

        concatAdapter =
            ConcatAdapter(
                ConcatAdapter.Config.Builder()
                    .setStableIdMode(ConcatAdapter.Config.StableIdMode.ISOLATED_STABLE_IDS)
                    .build(),
                headerAdapter,
                recommendAdapter,
            )

        binding.recycler.adapter = concatAdapter
        val spanCount = spanCountForWidth()
        val lm = GridLayoutManager(this, spanCount)
        lm.spanSizeLookup =
            object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    return if (position == 0) spanCount else 1
                }
            }
        binding.recycler.layoutManager = lm
        (binding.recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        binding.recycler.addOnChildAttachStateChangeListener(
            object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    view.setOnKeyListener { v, keyCode, event ->
                        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                        if (keyCode != KeyEvent.KEYCODE_DPAD_UP) return@setOnKeyListener false

                        val holder = binding.recycler.findContainingViewHolder(v) ?: return@setOnKeyListener false
                        val pos = holder.absoluteAdapterPosition.takeIf { it != RecyclerView.NO_POSITION } ?: return@setOnKeyListener false
                        if (pos <= 0) return@setOnKeyListener false
                        if (pos > spanCount) return@setOnKeyListener false
                        if (binding.recycler.canScrollVertically(-1)) return@setOnKeyListener false
                        return@setOnKeyListener headerAdapter.requestFocusPlay()
                    }
                }

                override fun onChildViewDetachedFromWindow(view: View) {
                    view.setOnKeyListener(null)
                }
            },
        )

        binding.swipeRefresh.setOnRefreshListener { load() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (commentsPopupImageViewerController?.dispatchKeyEvent(event) == true) return true
        val code = event.keyCode
        if (code == handledKey) {
            if (event.action == KeyEvent.ACTION_UP) handledKey = null
            return true
        }
        if (!detailReady || event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0 ||
            isFinishing || isDestroyed || PopupHost.peek(this)?.hasModalView() == true
        ) {
            return super.dispatchKeyEvent(event)
        }

        when (code) {
            KeyEvent.KEYCODE_MENU -> showQuickMenu()
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> playCurrentFromHeader()
            KeyEvent.KEYCODE_MOVE_HOME -> focusPlay()
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!binding.btnBack.hasFocus() && !binding.quickActions.hasFocus()) return super.dispatchKeyEvent(event)
                focusPlay()
            }
            else -> return super.dispatchKeyEvent(event)
        }
        handledKey = code
        return true
    }

    private fun focusPlay() {
        if (!detailReady || isFinishing || isDestroyed || PopupHost.peek(this)?.hasModalView() == true) return
        if (headerAdapter.requestFocusPlay()) {
            smoothScrollHeaderToTop()
            return
        }
        // The header may have been recycled while browsing recommendations.
        binding.recycler.doOnNextLayout {
            if (!isFinishing && !isDestroyed && PopupHost.peek(this)?.hasModalView() != true) {
                headerAdapter.requestFocusPlay()
            }
        }
        (binding.recycler.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(0, 0)
    }

    private fun smoothScrollHeaderToTop() {
        if (!this::binding.isInitialized) return
        if (!binding.recycler.canScrollVertically(-1)) return
        binding.recycler.smoothScrollToPositionStart(0)
    }

    private suspend fun fetchVideoDetail(): VideoDetail =
        withContext(Dispatchers.IO) {
            if (bvid.isNotBlank()) {
                BiliApi.videoDetail(bvid)
            } else {
                BiliApi.videoDetail(aid ?: 0L)
            }
        }

    private fun load() {
        val codeToken = ++requestToken
        loadJob?.cancel()
        if (detailReady) binding.swipeRefresh.isRefreshing = true else showLoadStatus(failed = false)
        loadJob =
            lifecycleScope.launch {
                try {
                    val ownerForHandoff = BiliClient.profileKey()
                    val detail = fetchVideoDetail()
                    if (codeToken != requestToken || isFinishing || isDestroyed) return@launch

                    val bangumiRedirect = parseBangumiRedirectUrl(detail.redirectUrl.orEmpty())
                    if (bangumiRedirect != null) {
                        startActivity(
                            Intent(this@VideoDetailActivity, BangumiDetailActivity::class.java)
                                .putExtra(BangumiDetailActivity.EXTRA_IS_DRAMA, false)
                                .apply {
                                    bangumiRedirect.epId?.let { epId ->
                                        putExtra(BangumiDetailActivity.EXTRA_EP_ID, epId)
                                        putExtra(BangumiDetailActivity.EXTRA_CONTINUE_EP_ID, epId)
                                    }
                                    bangumiRedirect.seasonId?.let { seasonId ->
                                        putExtra(BangumiDetailActivity.EXTRA_SEASON_ID, seasonId)
                                    }
                                },
                        )
                        finish()
                        return@launch
                    }

                    PlaybackDetailHandoff.offer(detail, ownerForHandoff)
                    val resolvedBvid = detail.bvid.trim().takeIf { it.isNotBlank() } ?: bvid
                    val resolvedAid = detail.aid?.takeIf { it > 0L } ?: aid
                    val resolvedCid = cid ?: detail.cid?.takeIf { it > 0L }

                    bvid = resolvedBvid
                    aid = resolvedAid
                    cid = resolvedCid

                    title = detail.title?.trim()?.takeIf { it.isNotBlank() } ?: title
                    desc = detail.description?.trim().orEmpty()
                    coverUrl = detail.coverUrl?.trim()?.takeIf { it.isNotBlank() } ?: coverUrl
                    tabId = detail.tabId ?: tabId
                    tabName = detail.tabName?.trim()?.takeIf { it.isNotBlank() }

                    val stat = detail.stat
                    metaText =
                        buildList {
                            detail.pubDateSec?.let { Format.pubDateText(it) }?.takeIf { it.isNotBlank() }?.let(::add)
                            stat.view?.let { add(getString(R.string.detail_views, Format.count(it))) }
                            stat.danmaku?.let { add(getString(R.string.detail_danmaku, Format.count(it))) }
                            stat.reply?.let { add(getString(R.string.detail_comments, Format.count(it))) }
                            stat.like?.let { add(getString(R.string.detail_likes, Format.count(it))) }
                            stat.coin?.let { add(getString(R.string.detail_coins, Format.count(it))) }
                            stat.favorite?.let { add(getString(R.string.detail_favorites, Format.count(it))) }
                        }.joinToString(" · ").ifBlank { null }

                    multiPage = detail.pages.size > 1
                    if (detail.pages.isNotEmpty() && detail.pages.none { it.cid == resolvedCid }) {
                        initialCardProgress = null
                    }
                    val duration = resolveCurrentVodDurationMsFromDetail(detail, resolvedCid ?: -1L)
                    playback = VideoDetailPlayback(duration)

                    val owner = detail.owner
                    ownerMid = owner?.mid?.takeIf { it > 0L } ?: ownerMid
                    ownerName = owner?.name?.trim()?.takeIf { it.isNotBlank() } ?: ownerName
                    ownerAvatar = owner?.avatarUrl?.trim()?.takeIf { it.isNotBlank() } ?: ownerAvatar

                    run {
                        val parsed = parseMultiPagePlaylistFromDetailWithUiCards(detail, bvid = resolvedBvid, aid = resolvedAid)
                        currentParts = parsed.items
                        currentPartsUiCards = parsed.uiCards
                    }

                    val ugcSeason = detail.ugcSeason
                    currentUgcSeasonTitle = ugcSeason?.title?.trim()?.takeIf { it.isNotBlank() }
                    currentUgcSeasonItems = emptyList()
                    currentUgcSeasonUiCards = emptyList()
                    currentUgcSeasonIndex = null
                    currentUgcSeasonId = ugcSeason?.id?.takeIf { it > 0L }
                    currentUgcSeasonOwnerMid = ugcSeason?.ownerMid?.takeIf { it > 0L } ?: ownerMid
                    if (ugcSeason != null) {
                        val parsed = parseUgcSeasonPlaylistFromDetailWithUiCards(ugcSeason)
                        currentUgcSeasonItems = parsed.items
                        currentUgcSeasonUiCards = parsed.uiCards
                    }
                    currentUgcSeasonIndex =
                        pickPlaylistIndexForCurrentMedia(currentUgcSeasonItems, resolvedBvid, resolvedAid, resolvedCid)
                            .takeIf { it >= 0 }

                    // Playback and the heading are usable before optional requests finish.
                    val firstLoad = !detailReady
                    detailReady = true
                    binding.detailStatus.isVisible = false
                    binding.quickActions.isVisible = true
                    binding.swipeRefresh.isVisible = true
                    binding.swipeRefresh.isRefreshing = false
                    relatedLoading = true
                    relatedFailed = false
                    applyHeader()
                    if (firstLoad) focusPlay()
                    refreshWatchState()
                    refreshActionButtonStatesFromServer(bvid = resolvedBvid, aid = resolvedAid)

                    val seasonId = currentUgcSeasonId
                    val mid = currentUgcSeasonOwnerMid
                    coroutineScope {
                        if (currentUgcSeasonItems.isEmpty() && seasonId != null && mid != null) {
                            launch season@{
                                val page = optionalData { BiliApi.ugcSeasonArchives(mid = mid, seasonId = seasonId, pageSize = 200) }
                                    ?: return@season
                                if (codeToken != requestToken || isFinishing || isDestroyed) return@season
                                val parsed = parseVideoCardsToPlaylistParsed(page.items, ::defaultVideoCardPlaylistItem)
                                currentUgcSeasonItems = parsed.items
                                currentUgcSeasonUiCards = parsed.uiCards
                                currentUgcSeasonIndex =
                                    pickPlaylistIndexForCurrentMedia(parsed.items, resolvedBvid, resolvedAid, resolvedCid)
                                        .takeIf { it >= 0 }
                                applyHeader()
                            }
                        }
                        launch labels@{
                            val fetched = optionalData { BiliApi.viewTags(bvid = resolvedBvid, aid = resolvedAid, cid = resolvedCid) }
                                ?: return@labels
                            if (codeToken != requestToken || isFinishing || isDestroyed || fetched == tags) return@labels
                            tags = fetched
                            applyHeader()
                        }
                        val related = optionalData { BiliApi.archiveRelated(bvid = resolvedBvid, aid = resolvedAid) }
                        if (codeToken != requestToken || isFinishing || isDestroyed) return@coroutineScope
                        relatedLoading = false
                        relatedFailed = related == null
                        if (related != null) recommendationCandidates = related
                        refreshVisibleRecommendations()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (codeToken != requestToken || isFinishing || isDestroyed) return@launch
                    AppLog.w("VideoDetail", "load failed: ${error.javaClass.simpleName}")
                    if (detailReady) {
                        relatedLoading = false
                        relatedFailed = true
                        headerAdapter.updateRecommendationTitle(recommendationTitle())
                        AppToast.show(this@VideoDetailActivity, getString(R.string.detail_refresh_failed))
                    } else {
                        showLoadStatus(failed = true)
                    }
                } finally {
                    if (codeToken == requestToken) binding.swipeRefresh.isRefreshing = false
                }
            }
    }

    private suspend fun <T> optionalData(fetch: suspend () -> T): T? =
        try {
            withContext(Dispatchers.IO) { fetch() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private fun pickPlaylistIndexForCurrentMedia(list: List<PlayerPlaylistItem>, bvid: String, aid: Long?, cid: Long?): Int {
        val safeBvid = bvid.trim()
        if (cid != null && cid > 0) {
            val byCid = list.indexOfFirst { it.cid == cid }
            if (byCid >= 0) return byCid
        }
        if (aid != null && aid > 0) {
            val byAid = list.indexOfFirst { it.aid == aid }
            if (byAid >= 0) return byAid
        }
        if (safeBvid.isNotBlank()) {
            val byBvid = list.indexOfFirst { it.bvid == safeBvid }
            if (byBvid >= 0) return byBvid
        }
        return -1
    }

    private fun recommendationTitle(): String =
        getString(
            when {
                recommendAdapter.itemCount > 0 -> R.string.video_recommendations
                relatedLoading -> R.string.detail_related_loading
                relatedFailed -> R.string.detail_related_failed
                recommendationCandidates.isNotEmpty() -> R.string.detail_related_filtered
                else -> R.string.detail_related_empty
            },
        )

    private fun primaryPlayLabel(): String =
        getString(
            if (playback.positionMs != null && BiliClient.prefs.playerAutoResumeEnabled) {
                R.string.my_btn_continue
            } else {
                R.string.my_btn_play
            },
        )

    private fun renderWatchStatus() {
        val duration = playback.durationMs?.let { Format.clock(it / 1000) }
        val watched = playback.positionMs?.let { Format.clock(it / 1000) }
        val label =
            when {
                watched == null -> duration
                duration == null -> getString(R.string.detail_watched, watched)
                else -> getString(R.string.detail_watched_duration, watched, duration)
            }
        headerAdapter.updateWatchStatus(label, playback.progressPermille, primaryPlayLabel())
    }

    private fun refreshWatchState() {
        watchJob?.cancel()
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        // Consume the listing only on the first display. A player round trip may have updated it.
        val currentCid = cid ?: -1L
        val profile = BiliClient.profileKey()
        watchProfile = profile.takeIf { currentCid > 0 && !BiliClient.prefs.privateViewing && BiliClient.cookies.hasSessData() }
        val fallback = watchProfile?.let { initialCardProgress?.forProfile(it) }
        initialCardProgress = null
        playback = playback.withHistory(currentCid, multiPage, resume = null, fallback = fallback)
        renderWatchStatus()
        if (watchProfile == null) return
        val video = bvid.takeIf { it.isNotBlank() } ?: return
        watchJob =
            lifecycleScope.launch {
                val history = optionalData { BiliApi.videoPlayerInfo(video, currentCid).resume } ?: return@launch
                if (isFinishing || isDestroyed || cid != currentCid || bvid != video ||
                    BiliClient.profileKey() != profile || BiliClient.prefs.privateViewing
                ) return@launch
                playback = playback.withHistory(currentCid, multiPage, history, fallback)
                renderWatchStatus()
            }
    }

    private fun renderWatchLater(adding: Boolean = watchLaterJob?.isActive == true) {
        val added = addedForProfile == BiliClient.profileKey()
        binding.btnWatchLater.isActivated = added
        binding.btnWatchLater.setText(
            when {
                adding -> R.string.detail_adding
                added -> R.string.detail_added
                else -> R.string.my_tab_toview
            },
        )
    }

    private fun addToWatchLater() {
        if (watchLaterJob?.isActive == true) return
        if (!BiliClient.cookies.hasSessData()) {
            AppToast.show(this, getString(R.string.detail_login_required))
            return
        }
        val profile = BiliClient.profileKey()
        if (addedForProfile == profile) {
            AppToast.show(this, getString(R.string.video_card_action_watch_later_done))
            return
        }
        val video = bvid.takeIf { it.isNotBlank() }
        val archive = aid
        renderWatchLater(adding = true)
        watchLaterJob =
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        if (BiliClient.profileKey() == profile) BiliApi.toViewAdd(bvid = video, aid = archive)
                    }
                    if (isFinishing || isDestroyed || BiliClient.profileKey() != profile) return@launch
                    addedForProfile = profile
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        AppToast.show(this@VideoDetailActivity, getString(R.string.video_card_action_watch_later_done))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (!isFinishing && !isDestroyed && BiliClient.profileKey() == profile &&
                        lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                    ) AppToast.show(this@VideoDetailActivity, getString(R.string.video_card_action_failed))
                } finally {
                    if (!isFinishing && !isDestroyed) renderWatchLater(adding = false)
                }
            }
    }

    private fun showQuickMenu() {
        val profile = BiliClient.profileKey()
        val currentCid = cid
        val bookmarks = currentCid?.let { BookmarkStore(this, profile, it) }
        val points = bookmarks?.points(playback.durationMs).orEmpty()
        val actions = buildList<Pair<String, () -> Unit>> {
            playback.positionMs?.takeIf { watchProfile == profile && !BiliClient.prefs.privateViewing }?.let { position ->
                add(getString(R.string.detail_continue_at, Format.clock(position / 1000)) to { playCurrentFromHeader(position) })
            }
            add(getString(R.string.detail_restart) to { playCurrentFromHeader(0L) })
            if (bookmarks != null && points.isNotEmpty()) {
                add(getString(R.string.detail_bookmarks, points.size) to {
                    AppPopup.singleChoice(
                        this@VideoDetailActivity,
                        getString(R.string.detail_bookmark_choose),
                        points.map { time ->
                            val note = bookmarks.note(time).takeIf { it.isNotEmpty() }
                            listOfNotNull(Format.clock(time / 1000), note).joinToString("  ·  ")
                        },
                        0,
                    ) { index, _ ->
                        if (!isFinishing && !isDestroyed && profile == BiliClient.profileKey() && cid == currentCid) {
                            points.getOrNull(index)?.let { playCurrentFromHeader(it) }
                        }
                    }
                    Unit
                })
            }
            if (addedForProfile != profile && watchLaterJob?.isActive != true) {
                add(getString(R.string.video_card_action_watch_later) to { addToWatchLater() })
            }
            if (aid != null) add(getString(R.string.player_btn_comments) to { openCommentsPopup() })
            if (ownerMid != null) add(getString(R.string.video_card_action_open_up) to { openUpDetail() })
        }
        AppPopup.singleChoice(this, getString(R.string.detail_menu_title), actions.map { it.first }, 0) { index, _ ->
            if (!isFinishing && !isDestroyed && profile == BiliClient.profileKey() && cid == currentCid) {
                actions.getOrNull(index)?.second?.invoke()
            }
        }
    }

    private fun playCurrentFromHeader(positionMs: Long? = null) {
        val safeBvid = bvid.trim()
        if (safeBvid.isBlank() && aid == null) {
            AppToast.show(this, getString(R.string.video_card_action_missing_video_id))
            return
        }

        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_BVID, safeBvid)
                .putExtra(PlayerActivity.EXTRA_CID, cid ?: -1L)
                .apply { aid?.let { putExtra(PlayerActivity.EXTRA_AID, it) } }
                .apply {
                    if (positionMs != null) {
                        putExtra(PlayerActivity.EXTRA_EXPLICIT_POSITION_MS, positionMs)
                    } else if (watchProfile == BiliClient.profileKey() &&
                        BiliClient.prefs.playerAutoResumeEnabled && !BiliClient.prefs.privateViewing
                    ) {
                        playback.positionMs?.let { putExtra(PlayerActivity.EXTRA_START_POSITION_MS, it) }
                    }
                }
                .apply { playlistToken?.let { putExtra(PlayerActivity.EXTRA_PLAYLIST_TOKEN, it) } }
                .apply { playlistIndex?.let { putExtra(PlayerActivity.EXTRA_PLAYLIST_INDEX, it) } },
        )
    }

    private fun playPart(index: Int) {
        val list = currentParts
        if (list.isEmpty() || index !in list.indices) return
        val picked = list[index]
        val safeBvid = picked.bvid.trim()
        if (safeBvid.isBlank()) return

        val token =
            PlayerPlaylistStore.put(
                items = list,
                index = index,
                source = "VideoDetail:multi_page:$safeBvid",
                uiCards = currentPartsUiCards,
            )
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_BVID, safeBvid)
                .putExtra(PlayerActivity.EXTRA_CID, picked.cid ?: -1L)
                .apply { picked.aid?.let { putExtra(PlayerActivity.EXTRA_AID, it) } }
                .putExtra(PlayerActivity.EXTRA_PLAYLIST_TOKEN, token)
                .putExtra(PlayerActivity.EXTRA_PLAYLIST_INDEX, index),
        )
    }

    private fun playSeasonItem(index: Int) {
        val list = currentUgcSeasonItems
        if (list.isEmpty() || index !in list.indices) return
        val picked = list[index]
        val safeBvid = picked.bvid.trim()
        if (safeBvid.isBlank()) return

        val token =
            PlayerPlaylistStore.put(
                items = list,
                index = index,
                source = "VideoDetail:ugc_season:$safeBvid",
                uiCards = currentUgcSeasonUiCards,
                continuation = buildUgcSeasonPlaylistContinuation(currentUgcSeasonUiCards),
            )
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_BVID, safeBvid)
                .putExtra(PlayerActivity.EXTRA_CID, picked.cid ?: -1L)
                .apply { picked.aid?.let { putExtra(PlayerActivity.EXTRA_AID, it) } }
                .putExtra(PlayerActivity.EXTRA_PLAYLIST_TOKEN, token)
                .putExtra(PlayerActivity.EXTRA_PLAYLIST_INDEX, index),
        )
    }

    private fun openUpDetail() {
        val mid = ownerMid?.takeIf { it > 0L }
        if (mid == null) {
            AppToast.show(this, "未获取到 UP 主信息")
            return
        }
        startActivity(
            Intent(this, UpDetailActivity::class.java)
                .putExtra(UpDetailActivity.EXTRA_MID, mid)
                .apply {
                    ownerName?.takeIf { it.isNotBlank() }?.let { putExtra(UpDetailActivity.EXTRA_NAME, it) }
                    ownerAvatar?.takeIf { it.isNotBlank() }?.let { putExtra(UpDetailActivity.EXTRA_AVATAR, it) }
                },
        )
    }

    private fun openRecommendDetail(position: Int) {
        openVideoDetailFromCards(
            cards = recommendAdapter.snapshot(),
            position = position,
            source = "VideoDetail:$bvid:recommend",
        )
    }

    private fun openUpDetailForCard(card: blbl.cat3399.core.model.VideoCard) {
        val targetMid = card.ownerMid?.takeIf { it > 0L } ?: return
        startActivity(
            Intent(this, UpDetailActivity::class.java)
                .putExtra(UpDetailActivity.EXTRA_MID, targetMid)
                .apply {
                    card.ownerName.takeIf { it.isNotBlank() }?.let { putExtra(UpDetailActivity.EXTRA_NAME, it) }
                    card.ownerFace?.takeIf { it.isNotBlank() }?.let { putExtra(UpDetailActivity.EXTRA_AVATAR, it) }
                },
        )
    }

    private fun refreshVisibleRecommendations(selectedPosition: Int? = null) {
        val visible = recommendationCandidates.filter(RecommendationFilters.read(this)::accepts)
        if (recommendAdapter.submitIfChanged(visible) && selectedPosition != null) {
            restoreRecommendFocus(selectedPosition)
        }
        headerAdapter.updateRecommendationTitle(recommendationTitle())
    }

    private fun removeRecommendCardAndRestoreFocus(stableKey: String) {
        val removedIndex = recommendAdapter.removeByStableKey(stableKey)
        if (removedIndex < 0) return
        recommendationCandidates = recommendationCandidates.filterNot { it.stableKey() == stableKey }
        headerAdapter.updateRecommendationTitle(recommendationTitle())
        restoreRecommendFocus(removedIndex)
    }

    private fun restoreRecommendFocus(removedIndex: Int) {
        binding.recycler.post {
            if (isFinishing || isDestroyed) return@post
            if (recommendAdapter.itemCount <= 0) {
                focusPlay()
                return@post
            }
            binding.recycler.requestFocusAdapterPositionReliable(
                position = 1 + removedIndex.coerceIn(0, recommendAdapter.itemCount - 1),
                smoothScroll = false,
                isAlive = { !isFinishing && !isDestroyed },
                onFocused = {},
            )
        }
    }

    private fun buildUgcSeasonPlaylistContinuation(
        cards: List<blbl.cat3399.core.model.VideoCard>,
    ): PlayerPlaylistContinuation? {
        val seasonId = currentUgcSeasonId?.takeIf { it > 0L } ?: return null
        val mid = currentUgcSeasonOwnerMid?.takeIf { it > 0L } ?: return null
        return buildFreshVideoCardPlaylistContinuation(
            seedCards = cards,
            nextCursor = 1,
            hasMore = cards.isNotEmpty(),
            playlistItemFactory = ::defaultVideoCardPlaylistItem,
        ) { pageNum ->
            val safePageNum = pageNum.coerceAtLeast(1)
            val archivesPage = BiliApi.ugcSeasonArchives(mid = mid, seasonId = seasonId, pageNum = safePageNum, pageSize = 200)
            val parsed = parseVideoCardsToPlaylistParsed(archivesPage.items, ::defaultVideoCardPlaylistItem)
            val totalCount = archivesPage.totalCount
            val hasMore = totalCount?.let { safePageNum * 200 < it } ?: (parsed.uiCards.size >= 200)
            VideoCardPlaylistPage(
                cards = parsed.uiCards,
                nextCursor = safePageNum + 1,
                hasMore = hasMore,
                canAdvance = hasMore && parsed.uiCards.isNotEmpty(),
            )
        }
    }

    private fun onVideoTagClick(tag: VideoTag) {
        val safeTagName = tag.tagName.trim().takeIf { it.isNotBlank() }
        if (safeTagName == null) return

        startActivity(
            Intent(this, TagDetailActivity::class.java)
                .putExtra(TagDetailActivity.EXTRA_TAG_NAME, safeTagName),
        )
    }

    private fun spanCountForWidth(): Int {
        val dm = resources.displayMetrics
        val widthDp = dm.widthPixels / dm.density
        return GridSpanPolicy.fixedSpanCountForWidthDp(
            widthDp = widthDp,
            overrideSpanCount = BiliClient.prefs.gridSpanCount,
        )
    }

    companion object {
        const val EXTRA_BVID: String = "bvid"
        const val EXTRA_CID: String = "cid"
        const val EXTRA_AID: String = "aid"
        const val EXTRA_TITLE: String = "title"
        const val EXTRA_COVER_URL: String = "cover_url"
        const val EXTRA_OWNER_NAME: String = "owner_name"
        const val EXTRA_OWNER_AVATAR: String = "owner_avatar"
        const val EXTRA_OWNER_MID: String = "owner_mid"
        const val EXTRA_PLAYLIST_TOKEN: String = "playlist_token"
        const val EXTRA_PLAYLIST_INDEX: String = "playlist_index"
        internal const val EXTRA_CARD_PROFILE = "detail_card_profile"
        internal const val EXTRA_CARD_PROGRESS_SEC = "detail_card_progress_sec"

        private const val ACTIVITY_STACK_GROUP: String = "video_detail_flow"
        private const val ACTIVITY_STACK_MAX_DEPTH: Int = 3
    }

    private fun applyHeader() {
        if (!this::headerAdapter.isInitialized) return
        headerAdapter.update(
            title = title,
            metaText = metaText,
            desc = desc,
            coverUrl = coverUrl,
            usePosterCover = false,
            upName = ownerName,
            upAvatar = ownerAvatar,
            tabName = tabName,
            tags = tags,
            primaryButtonText = primaryPlayLabel(),
            secondaryButtonText = null,
            showActions = true,
            actionLiked = actionLiked,
            actionCoinCount = actionCoinCount,
            actionFavored = actionFavored,
            showCommentsAction = aid?.takeIf { it > 0L } != null,
            partsHeaderText = buildPartsHeaderText(cardsCount = currentPartsUiCards.size),
            partsCards = partsCardsForDisplay(),
            partsSelectedKey = resolvePartsSelectedKey(),
            partsOrderReversed = partsOrderReversed,
            seasonHeaderText = buildSeasonHeaderText(),
            seasonCards = seasonCardsForDisplay(),
            seasonSelectedKey = resolveSeasonSelectedKey(),
            seasonOrderReversed = seasonOrderReversed,
            recommendHeaderText = recommendationTitle(),
        )
    }

    private fun partsCardsForDisplay(): List<blbl.cat3399.core.model.VideoCard> =
        if (partsOrderReversed) currentPartsUiCards.asReversed() else currentPartsUiCards

    private fun seasonCardsForDisplay(): List<blbl.cat3399.core.model.VideoCard> =
        if (seasonOrderReversed) currentUgcSeasonUiCards.asReversed() else currentUgcSeasonUiCards

    private fun buildPartsHeaderText(cardsCount: Int): String? {
        if (cardsCount <= 1) return null
        return getString(R.string.detail_parts_count, cardsCount)
    }

    private fun buildSeasonHeaderText(): String? {
        val count = currentUgcSeasonUiCards.size
        if (count <= 1) return null
        val safeTitle = currentUgcSeasonTitle?.trim().takeIf { !it.isNullOrBlank() }
        return safeTitle?.let { getString(R.string.detail_season_title, it, count) }
            ?: getString(R.string.detail_season_count, count)
    }

    private fun resolvePartsSelectedKey(): String? {
        val pickedCid = cid?.takeIf { it > 0L } ?: return null
        val card = currentPartsUiCards.firstOrNull { it.cid == pickedCid } ?: return null
        return cardStableKey(card)
    }

    private fun resolveSeasonSelectedKey(): String? {
        val idx = currentUgcSeasonIndex?.takeIf { it >= 0 } ?: return null
        val card = currentUgcSeasonUiCards.getOrNull(idx) ?: return null
        return cardStableKey(card)
    }

    private fun playPartByUiCard(card: blbl.cat3399.core.model.VideoCard) {
        val pickedCid = card.cid?.takeIf { it > 0L } ?: return
        val idx = currentPartsUiCards.indexOfFirst { it.cid == pickedCid }.takeIf { it >= 0 } ?: return
        playPart(idx)
    }

    private fun playSeasonByUiCard(card: blbl.cat3399.core.model.VideoCard) {
        val safeBvid = card.bvid.trim().takeIf { it.isNotBlank() }
        val safeCid = card.cid?.takeIf { it > 0L }
        val idx =
            currentUgcSeasonUiCards.indexOfFirst {
                (safeCid != null && it.cid == safeCid) ||
                    (safeBvid != null && it.bvid.trim() == safeBvid)
            }.takeIf { it >= 0 } ?: return
        playSeasonItem(idx)
    }

    private fun cardStableKey(card: blbl.cat3399.core.model.VideoCard): String =
        buildString {
            append(card.bvid)
            append('|')
            append(card.cid ?: -1L)
            append('|')
            append(card.aid ?: -1L)
            append('|')
            append(card.epId ?: -1L)
            append('|')
            append(card.title)
        }

    private fun openRegionTab(tab: String) {
        val safeRid = tabId?.takeIf { it > 0 }
        val safeTab = tab.trim().takeIf { it.isNotBlank() }
        if (safeRid == null || safeTab == null) {
            AppToast.show(this, "未获取到分区信息")
            return
        }
        startActivity(
            Intent(this, RegionDetailActivity::class.java)
                .putExtra(RegionDetailActivity.EXTRA_RID, safeRid)
                .putExtra(RegionDetailActivity.EXTRA_TITLE, safeTab),
        )
    }

    private fun openCommentsPopup() {
        if (commentsPopupHandle?.isShowing == true) {
            commentsPopupController?.focusRoot()
            return
        }

        val requestAid = aid?.takeIf { it > 0L }
        if (requestAid == null) {
            AppToast.show(this, getString(R.string.player_comment_no_aid))
            return
        }

        var popupBinding: ViewVideoCommentsPopupBinding?
        var imageViewer: VideoCommentImageViewerController? = null
        var controller: VideoCommentsPanelController? = null
        var handle: PopupHandle? = null
        var popupAttached = false

        handle =
            AppPopup.custom(
                context = this,
                title = getString(R.string.player_btn_comments),
                cancelable = true,
                actions = emptyList(),
                preferredActionRole = null,
                autoFocus = false,
                modalSizing =
                    PopupModalSizing(
                        widthRatio = 0.86f,
                        maxWidthDp = 1120f,
                        maxHeightRatio = 0.90f,
                    ),
                onModalAttached = {
                    popupAttached = true
                    controller?.showRoot()
                    controller?.ensureLoaded()
                    controller?.focusRoot()
                },
                onDismiss = {
                    popupAttached = false
                    controller?.release()
                    if (commentsPopupController === controller) commentsPopupController = null
                    if (commentsPopupImageViewerController === imageViewer) commentsPopupImageViewerController = null
                    if (commentsPopupHandle === handle) commentsPopupHandle = null
                    popupBinding = null
                },
                onBackPressed = {
                    controller?.handleBack() == true
                },
                content = { dialogContext ->
                    val b = ViewVideoCommentsPopupBinding.inflate(LayoutInflater.from(dialogContext))
                    val commentViews = IncludeVideoCommentsPanelContentBinding.bind(b.commentsPopupContent)
                    val imageViews = IncludeVideoCommentImageViewerContentBinding.bind(b.commentImageViewer)
                    // The popup card has a tighter width than the player side panel. Reserve
                    // extra horizontal focus-safe space for the shared 1.02x comment-card scale.
                    val focusSafeH = b.root.resources.getDimensionPixelSize(R.dimen.player_comments_recycler_padding_h)
                    listOf(commentViews.recyclerComments, commentViews.recyclerCommentThread).forEach { recycler ->
                        recycler.setPadding(
                            focusSafeH * 2,
                            recycler.paddingTop,
                            focusSafeH * 2,
                            recycler.paddingBottom + focusSafeH * 8,
                        )
                        recycler.addOnChildAttachStateChangeListener(
                            object : androidx.recyclerview.widget.RecyclerView.OnChildAttachStateChangeListener {
                                override fun onChildViewAttachedToWindow(child: View) {
                                    child.setOnFocusChangeListener { focusedCard, hasFocus ->
                                        if (!hasFocus) return@setOnFocusChangeListener
                                        recycler.post {
                                            val visible = android.graphics.Rect()
                                            if (!recycler.getGlobalVisibleRect(visible)) return@post
                                            val location = IntArray(2)
                                            focusedCard.getLocationOnScreen(location)
                                            val cardTop = location[1]
                                            val cardBottom = cardTop + focusedCard.height
                                            val safeInset = focusSafeH
                                            val delta = when {
                                                cardBottom + safeInset > visible.bottom -> cardBottom + safeInset - visible.bottom
                                                cardTop - safeInset < visible.top -> cardTop - safeInset - visible.top
                                                else -> 0
                                            }
                                            if (delta != 0) recycler.scrollBy(0, delta)
                                        }
                                    }
                                }

                                override fun onChildViewDetachedFromWindow(child: View) {
                                    child.setOnFocusChangeListener(null)
                                }
                            },
                        )
                    }
                    popupBinding = b

                    imageViewer =
                        VideoCommentImageViewerController(
                            views =
                                VideoCommentImageViewerViews(
                                    container = b.commentImageViewer,
                                    image = imageViews.ivCommentImage,
                                    previous = imageViews.ivCommentImagePrev,
                                    next = imageViews.ivCommentImageNext,
                            ),
                            currentFocusProvider = { window?.decorView?.findFocus() },
                            fallbackFocusProvider = {
                                val currentBinding = popupBinding
                                if (currentBinding == null) {
                                    null
                                } else if (commentViews.recyclerCommentThread.visibility == View.VISIBLE) {
                                    commentViews.recyclerCommentThread
                                } else {
                                    commentViews.recyclerComments
                                }
                            },
                        )
                    b.commentImageViewer.setOnKeyListener { _, _, event ->
                        imageViewer?.dispatchKeyEvent(event) == true
                    }

                    controller =
                        VideoCommentsPanelController(
                            context = this@VideoDetailActivity,
                            scope = lifecycleScope,
                            views =
                                VideoCommentsPanelViews(
                                    sortRow = commentViews.rowCommentSort,
                                    sortHot = commentViews.chipCommentSortHot,
                                    sortNew = commentViews.chipCommentSortNew,
                                    comments = commentViews.recyclerComments,
                                    thread = commentViews.recyclerCommentThread,
                                    hint = commentViews.tvCommentsHint,
                                ),
                            oidProvider = { requestAid },
                            upMidProvider = { ownerMid ?: 0L },
                            imageViewer = imageViewer,
                            isActive = {
                                popupAttached &&
                                    !isFinishing &&
                                    !isDestroyed &&
                                    (handle == null || handle?.isShowing == true)
                            },
                        )

                    b.root
                },
            )

        commentsPopupHandle = handle
        commentsPopupController = controller
        commentsPopupImageViewerController = imageViewer

        if (handle == null) {
            controller?.release()
            commentsPopupController = null
            commentsPopupImageViewerController = null
        }
    }

    private fun updateSocial() {
        if (!isFinishing && !isDestroyed) headerAdapter.updateSocial(actionLiked, actionCoinCount, actionFavored)
    }

    private fun refreshActionButtonStatesFromServer(
        bvid: String,
        aid: Long?,
    ) {
        if (!BiliClient.cookies.hasSessData()) return
        val requestBvid = bvid.trim().takeIf { it.isNotBlank() } ?: return
        val requestAid = aid?.takeIf { it > 0L }

        socialStateFetchJob?.cancel()
        val token = ++socialStateFetchToken
        val baselineLiked = actionLiked
        val baselineCoinCount = actionCoinCount
        val baselineFavored = actionFavored

        socialStateFetchJob =
            lifecycleScope.launch {
                try {
                    val (liked, coins, favoured) =
                        withContext(Dispatchers.IO) {
                            coroutineScope {
                                val likedJob =
                                    async {
                                        runCatching { BiliApi.archiveHasLike(bvid = requestBvid, aid = requestAid) }.getOrNull()
                                    }
                                val coinsJob =
                                    async {
                                        runCatching { BiliApi.archiveCoins(bvid = requestBvid, aid = requestAid) }.getOrNull()
                                    }
                                val favouredJob =
                                    async {
                                        runCatching { BiliApi.archiveFavoured(bvid = requestBvid, aid = requestAid) }.getOrNull()
                                    }
                                Triple(likedJob.await(), coinsJob.await(), favouredJob.await())
                            }
                        }

                    if (token != socialStateFetchToken) return@launch
                    if (this@VideoDetailActivity.bvid != requestBvid) return@launch
                    if (requestAid != null && this@VideoDetailActivity.aid != requestAid) return@launch

                    var changed = false
                    liked?.let { value ->
                        if (tripleActionJob?.isActive != true && likeActionJob?.isActive != true && actionLiked == baselineLiked) {
                            actionLiked = value
                            changed = true
                        }
                    }
                    coins?.let { value ->
                        if (tripleActionJob?.isActive != true && coinActionJob?.isActive != true && actionCoinCount == baselineCoinCount) {
                            actionCoinCount = value.coerceIn(0, 2)
                            changed = true
                        }
                    }
                    favoured?.let { value ->
                        if (
                            tripleActionJob?.isActive != true &&
                            favDialogJob?.isActive != true &&
                            favApplyJob?.isActive != true &&
                            actionFavored == baselineFavored
                        ) {
                            actionFavored = value
                            changed = true
                        }
                    }
                    if (changed) updateSocial()
                } finally {
                    if (token == socialStateFetchToken) socialStateFetchJob = null
                }
            }
    }

    private fun onLikeButtonLongPressed() {
        if (tripleActionJob?.isActive == true) return
        if (
            likeActionJob?.isActive == true ||
            coinActionJob?.isActive == true ||
            favDialogJob?.isActive == true ||
            favApplyJob?.isActive == true
        ) {
            AppToast.show(this, "操作进行中，请稍后")
            return
        }
        if (!BiliClient.cookies.hasSessData()) {
            AppToast.show(this, "请先登录后再一键三连")
            return
        }

        val requestBvid = bvid.trim().takeIf { it.isNotBlank() } ?: return
        val requestAid = aid?.takeIf { it > 0L }
        val selfMid = BiliClient.cookies.getCookieValue("DedeUserID")?.trim()?.toLongOrNull()?.takeIf { it > 0L }
        val initialState =
            ArchiveTripleActionState(
                liked = actionLiked,
                coinCount = actionCoinCount,
                favored = actionFavored,
            )

        if (initialState.isSatisfied) {
            AppToast.show(this, "已完成三连")
            return
        }

        tripleActionJob =
            lifecycleScope.launch {
                try {
                    val result =
                        executeArchiveTripleAction(
                            bvid = requestBvid,
                            aid = requestAid,
                            selfMid = selfMid,
                            initialState = initialState,
                            isStillValid = {
                                this@VideoDetailActivity.bvid == requestBvid &&
                                    (requestAid == null || this@VideoDetailActivity.aid == requestAid)
                            },
                        )
                    actionLiked = result.state.liked
                    actionCoinCount = result.state.coinCount
                    actionFavored = result.state.favored
                    updateSocial()
                    AppToast.show(this@VideoDetailActivity, result.toastMessage())
                } catch (t: Throwable) {
                    if (t is CancellationException) return@launch
                    AppLog.w("VideoAction", "triple action failed bvid=$requestBvid aid=$requestAid", t)
                    AppToast.show(this@VideoDetailActivity, getString(R.string.video_card_action_failed))
                } finally {
                    tripleActionJob = null
                    updateSocial()
                }
            }
    }

    private fun onLikeButtonClicked() {
        if (tripleActionJob?.isActive == true) return
        if (likeActionJob?.isActive == true) return
        if (!BiliClient.cookies.hasSessData()) {
            AppToast.show(this, "请先登录后再点赞")
            return
        }
        val requestBvid = bvid.trim().takeIf { it.isNotBlank() } ?: return
        val targetLike = !actionLiked

        likeActionJob =
            lifecycleScope.launch {
                try {
                    BiliApi.archiveLike(bvid = requestBvid, aid = aid, like = targetLike)
                    if (bvid != requestBvid) return@launch
                    actionLiked = targetLike
                    AppToast.show(this@VideoDetailActivity, if (targetLike) "点赞成功" else "已取消点赞")
                } catch (t: Throwable) {
                    if (t is CancellationException) return@launch
                    val e = t as? BiliApiException
                    if (targetLike && e?.apiCode == 65006) {
                        if (bvid != requestBvid) return@launch
                        actionLiked = true
                        AppToast.show(this@VideoDetailActivity, "已点赞")
                    } else {
                        AppLog.w("VideoAction", "like failed bvid=$requestBvid wantLike=$targetLike", t)
                        AppToast.show(this@VideoDetailActivity, getString(R.string.video_card_action_failed))
                    }
                } finally {
                    likeActionJob = null
                    updateSocial()
                }
            }
    }

    private fun onCoinButtonClicked() {
        if (tripleActionJob?.isActive == true) return
        if (coinActionJob?.isActive == true) return
        if (actionCoinCount >= 2) return
        if (!BiliClient.cookies.hasSessData()) {
            AppToast.show(this, "请先登录后再投币")
            return
        }
        val requestBvid = bvid.trim().takeIf { it.isNotBlank() } ?: return

        coinActionJob =
            lifecycleScope.launch {
                try {
                    BiliApi.coinAdd(bvid = requestBvid, aid = aid, multiply = 1, selectLike = false)
                    if (bvid != requestBvid) return@launch
                    actionCoinCount = (actionCoinCount + 1).coerceAtMost(2)
                    AppToast.show(this@VideoDetailActivity, "投币成功")
                } catch (t: Throwable) {
                    if (t is CancellationException) return@launch
                    val e = t as? BiliApiException
                    if (e?.apiCode == 34005) {
                        if (bvid != requestBvid) return@launch
                        actionCoinCount = 2
                        AppToast.show(this@VideoDetailActivity, "已达到投币上限")
                    } else {
                        AppLog.w("VideoAction", "coin failed bvid=$requestBvid", t)
                        AppToast.show(this@VideoDetailActivity, getString(R.string.video_card_action_failed))
                    }
                } finally {
                    coinActionJob = null
                    updateSocial()
                }
            }
    }

    private fun onFavButtonClicked() {
        if (tripleActionJob?.isActive == true) return
        if (favDialogJob?.isActive == true || favApplyJob?.isActive == true) return
        val selfMid = BiliClient.cookies.getCookieValue("DedeUserID")?.trim()?.toLongOrNull()?.takeIf { it > 0L }
        if (selfMid == null) {
            AppToast.show(this, "请先登录后再收藏")
            return
        }
        val rid = aid?.takeIf { it > 0L }
        if (rid == null) {
            AppToast.show(this, "未获取到 aid，暂不支持收藏")
            return
        }
        val requestBvid = bvid
        val requestAid = rid

        favDialogJob =
            lifecycleScope.launch {
                try {
                    val folders =
                        withContext(Dispatchers.IO) {
                            BiliApi.favFoldersWithState(upMid = selfMid, rid = requestAid)
                        }
                    if (bvid != requestBvid) return@launch
                    if (folders.isEmpty()) {
                        AppToast.show(this@VideoDetailActivity, "未获取到收藏夹")
                        return@launch
                    }

                    val initial = folders.filter { it.favState }.map { it.mediaId }.toSet()
                    actionFavored = initial.isNotEmpty()
                    updateSocial()

                    val labels =
                        folders.map { folder ->
                            if (folder.favState) "${folder.title}（已收藏）" else folder.title
                        }
                    AppPopup.singleChoice(
                        context = this@VideoDetailActivity,
                        title = "选择收藏夹",
                        items = labels,
                        checkedIndex = 0,
                        onDismiss = { binding.recycler.post { headerAdapter.requestFocusFav() } },
                    ) { index, _ ->
                        val picked = folders.getOrNull(index)
                        if (picked == null) {
                            binding.recycler.post { headerAdapter.requestFocusFav() }
                            return@singleChoice
                        }

                        val nextSelected = initial.toMutableSet()
                        if (nextSelected.contains(picked.mediaId)) nextSelected.remove(picked.mediaId) else nextSelected.add(picked.mediaId)
                        val add = (nextSelected - initial).toList()
                        val del = (initial - nextSelected).toList()
                        if (add.isNotEmpty() || del.isNotEmpty()) {
                            applyFavSelection(
                                requestBvid = requestBvid,
                                rid = requestAid,
                                add = add,
                                del = del,
                                selected = nextSelected.toSet(),
                            )
                        }
                        binding.recycler.post { headerAdapter.requestFocusFav() }
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) return@launch
                    AppLog.w("VideoAction", "load favorites failed bvid=$requestBvid aid=$requestAid", t)
                    AppToast.show(this@VideoDetailActivity, getString(R.string.detail_folders_failed))
                } finally {
                    favDialogJob = null
                    updateSocial()
                }
            }
    }

    private fun applyFavSelection(
        requestBvid: String,
        rid: Long,
        add: List<Long>,
        del: List<Long>,
        selected: Set<Long>,
    ) {
        if (favApplyJob?.isActive == true) return
        favApplyJob =
            lifecycleScope.launch {
                try {
                    BiliApi.favResourceDeal(rid = rid, addMediaIds = add, delMediaIds = del)
                    if (bvid != requestBvid) return@launch
                    actionFavored = selected.isNotEmpty()
                    updateSocial()
                    AppToast.show(this@VideoDetailActivity, "收藏已更新")
                } catch (t: Throwable) {
                    if (t is CancellationException) return@launch
                    AppLog.w("VideoAction", "favorite failed aid=$rid add=$add del=$del", t)
                    AppToast.show(this@VideoDetailActivity, getString(R.string.video_card_action_failed))
                } finally {
                    favApplyJob = null
                    updateSocial()
                }
            }
    }
}
