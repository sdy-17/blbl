package blbl.cat3399.core.api

import blbl.cat3399.BuildConfig
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.prefs.AppPrefs
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

object SponsorBlockApi {
    private const val TAG = "SponsorBlockApi"
    private const val PROJECT_URL = "https://github.com/sdy-17/blbl"
    private const val ACTION_POI = "poi"

    enum class FetchState {
        SUCCESS,
        NOT_FOUND,
        ERROR,
    }

    data class Segment(
        val cid: Long?,
        val startMs: Long,
        val endMs: Long,
        val category: String?,
        val uuid: String?,
        val actionType: String?,
    )

    internal data class RawSegment(
        val cid: String?,
        val category: String?,
        val actionType: String?,
        val uuid: String?,
        val startSec: Double,
        val endSec: Double,
    )

    data class FetchResult(
        val state: FetchState,
        val segments: List<Segment> = emptyList(),
        val detail: String? = null,
    )

    enum class SubmitState {
        SUCCESS,
        ERROR,
    }

    data class SubmitSegment(
        val startMs: Long,
        val endMs: Long,
        val category: String,
        val actionType: String = "skip",
    )

    data class SubmittedSegment(
        val uuid: String?,
        val startMs: Long,
        val endMs: Long,
        val category: String?,
    )

    data class SubmitResult(
        val state: SubmitState,
        val segments: List<SubmittedSegment> = emptyList(),
        val httpCode: Int = 0,
        val detail: String? = null,
    )

    private data class RequestAttempt(
        val result: FetchResult,
        val isRetryableFailure: Boolean,
    )

    private data class SubmitAttempt(
        val result: SubmitResult,
        val isRetryableFailure: Boolean,
    )

    @Volatile
    private var preferredDefaultQueryBaseUrl: String? = null

    @Volatile
    private var preferredDefaultSubmitBaseUrl: String? = null

    internal fun resetPreferredDefaultServer() {
        preferredDefaultQueryBaseUrl = null
        preferredDefaultSubmitBaseUrl = null
    }

    internal fun candidateServerBaseUrls(
        configuredBaseUrl: String,
        forSubmit: Boolean = false,
        preferredDefault: String? = null,
    ): List<String> {
        val primary = AppPrefs.resolvePlayerAutoSkipServerBaseUrl(configuredBaseUrl)
        if (primary != AppPrefs.DEFAULT_PLAYER_AUTO_SKIP_SERVER_BASE_URL) {
            return listOf(primary)
        }
        val fallbacks =
            if (forSubmit) {
                AppPrefs.DEFAULT_PLAYER_AUTO_SKIP_SUBMIT_FALLBACK_SERVER_BASE_URLS
            } else {
                AppPrefs.DEFAULT_PLAYER_AUTO_SKIP_FALLBACK_SERVER_BASE_URLS
            }
        val defaults = LinkedHashSet<String>(1 + fallbacks.size)
        defaults.add(primary)
        for (url in fallbacks) {
            val normalized = AppPrefs.normalizePlayerAutoSkipServerBaseUrl(url) ?: continue
            defaults.add(normalized)
        }
        val ordered = defaults.toMutableList()
        val preferred = preferredDefault?.takeIf { it in ordered }
        if (preferred != null && ordered.firstOrNull() != preferred) {
            ordered.remove(preferred)
            ordered.add(0, preferred)
        }
        return ordered
    }

    suspend fun skipSegments(bvid: String, cid: Long, forceRefresh: Boolean = false): FetchResult {
        val safeBvid = bvid.trim()
        if (safeBvid.isBlank() || cid <= 0L) {
            return FetchResult(state = FetchState.NOT_FOUND, detail = "invalid_args")
        }

        val exact = querySkipSegments(bvid = safeBvid, cid = cid, forceRefresh = forceRefresh)
        if (exact.state == FetchState.SUCCESS) {
            val picked = pickSegmentsForCid(exact.segments, cid)
            if (picked.isNotEmpty()) {
                return exact.copy(segments = picked).annotate("exact_cid").also { logResult(safeBvid, cid, it) }
            }
        }

        val fallback = querySkipSegments(bvid = safeBvid, cid = null, forceRefresh = forceRefresh)
        val result =
            when (fallback.state) {
                FetchState.SUCCESS -> {
                    val picked = pickSegmentsForCid(fallback.segments, cid)
                    if (picked.isNotEmpty()) {
                        fallback.copy(segments = picked).annotate("fallback_no_cid")
                    } else {
                        fallback
                            .copy(state = FetchState.NOT_FOUND, segments = emptyList())
                            .annotate(if (fallback.segments.isEmpty()) "fallback_empty" else "fallback_cid_mismatch")
                    }
                }

                FetchState.NOT_FOUND -> {
                    when (exact.state) {
                        FetchState.SUCCESS -> exact.copy(state = FetchState.NOT_FOUND, segments = emptyList()).annotate("exact_empty")
                        FetchState.NOT_FOUND -> FetchResult(state = FetchState.NOT_FOUND, detail = "not_found")
                        FetchState.ERROR -> FetchResult(state = FetchState.NOT_FOUND, detail = "fallback_not_found")
                    }
                }

                FetchState.ERROR -> {
                    when (exact.state) {
                        FetchState.SUCCESS -> fallback.annotate("exact_empty")
                        FetchState.NOT_FOUND -> fallback.annotate("exact_not_found")
                        FetchState.ERROR -> {
                            val exactDetail = exact.detail ?: "exact_error"
                            val fallbackDetail = fallback.detail ?: "fallback_error"
                            FetchResult(state = FetchState.ERROR, detail = "exact=$exactDetail; fallback=$fallbackDetail")
                        }
                    }
                }
            }
        logResult(safeBvid, cid, result)
        return result
    }

    suspend fun submitSkipSegments(
        bvid: String,
        cid: Long,
        userId: String,
        videoDurationMs: Long,
        segments: List<SubmitSegment>,
    ): SubmitResult {
        val safeBvid = bvid.trim()
        val safeUserId = userId.trim()
        val validSegments =
            segments.filter { segment ->
                segment.startMs >= 0L &&
                    segment.endMs > segment.startMs &&
                    segment.category.trim().isNotBlank() &&
                    segment.actionType.trim().isNotBlank()
            }
        if (safeBvid.isBlank() || cid <= 0L || safeUserId.length < 30 || validSegments.isEmpty()) {
            return SubmitResult(state = SubmitState.ERROR, detail = "invalid_args")
        }

        val configuredBaseUrl = BiliClient.prefs.playerAutoSkipServerBaseUrl
        val isDefault = configuredBaseUrl == AppPrefs.DEFAULT_PLAYER_AUTO_SKIP_SERVER_BASE_URL
        val candidates =
            candidateServerBaseUrls(
                configuredBaseUrl = configuredBaseUrl,
                forSubmit = true,
                preferredDefault = if (isDefault) preferredDefaultSubmitBaseUrl else null,
            )
        val bodyText =
            buildSubmitSkipSegmentsJson(
                bvid = safeBvid,
                cid = cid,
                userId = safeUserId,
                userAgent = "${BuildConfig.APPLICATION_ID}/${BuildConfig.VERSION_NAME}",
                videoDurationMs = videoDurationMs,
                segments = validSegments,
            ).toString()

        val failures = ArrayList<String>(candidates.size)
        for ((index, baseUrl) in candidates.withIndex()) {
            val attempt =
                submitSkipSegmentsOnce(
                    baseUrl = baseUrl,
                    bodyText = bodyText,
                )
            if (!attempt.isRetryableFailure) {
                if (isDefault && attempt.result.state == SubmitState.SUCCESS) {
                    preferredDefaultSubmitBaseUrl = baseUrl
                }
                return attempt.result.also { logSubmitResult(safeBvid, cid, it) }
            }
            failures.add(attempt.result.detail ?: "base=$baseUrl error")
            if (index + 1 < candidates.size) {
                AppLog.w(
                    TAG,
                    "submitSkipSegments retryable failure on base=$baseUrl, next=${candidates[index + 1]} " +
                        "bvid=$safeBvid cid=$cid detail=${attempt.result.detail.orEmpty()}",
                )
            }
        }
        return SubmitResult(
            state = SubmitState.ERROR,
            detail = failures.joinToString("; "),
        ).also { logSubmitResult(safeBvid, cid, it) }
    }

    private suspend fun submitSkipSegmentsOnce(
        baseUrl: String,
        bodyText: String,
    ): SubmitAttempt {
        val url = "$baseUrl/api/skipSegments"
        return runCatching {
            BiliClient.requestStringResponse(
                url = url,
                method = "POST",
                headers = sponsorBlockRequestHeaders(),
                body = bodyText.toRequestBody("application/json; charset=utf-8".toMediaType()),
                noCookies = true,
            )
        }.fold(
            onSuccess = { response ->
                if (!response.isSuccessful) {
                    val isHtml404 = response.code == 404 && isHtmlErrorBody(response.body)
                    val retryable = isRetryableHttpCode(response.code) || isHtml404
                    return SubmitAttempt(
                        result =
                            SubmitResult(
                                state = SubmitState.ERROR,
                                httpCode = response.code,
                                detail = "http_${response.code}: ${extractErrorMessage(response.body)} base=$baseUrl",
                            ),
                        isRetryableFailure = retryable,
                    )
                }
                val parsed =
                    runCatching { parseSubmitResponse(response.body) }
                        .getOrElse { t ->
                            return SubmitAttempt(
                                result =
                                    SubmitResult(
                                        state = SubmitState.ERROR,
                                        httpCode = response.code,
                                        detail = "parse:${t.message.orEmpty()} base=$baseUrl",
                                    ),
                                isRetryableFailure = false,
                            )
                        }
                SubmitAttempt(
                    result =
                        SubmitResult(
                            state = SubmitState.SUCCESS,
                            segments = parsed,
                            httpCode = response.code,
                            detail = "base=$baseUrl",
                        ),
                    isRetryableFailure = false,
                )
            },
            onFailure = { t ->
                SubmitAttempt(
                    result =
                        SubmitResult(
                            state = SubmitState.ERROR,
                            detail = "${t.javaClass.simpleName}:${t.message.orEmpty()} base=$baseUrl",
                        ),
                    isRetryableFailure = isRetryableNetworkFailure(t),
                )
            },
        )
    }

    private suspend fun querySkipSegments(bvid: String, cid: Long?, forceRefresh: Boolean): FetchResult {
        val configuredBaseUrl = BiliClient.prefs.playerAutoSkipServerBaseUrl
        val isDefault = configuredBaseUrl == AppPrefs.DEFAULT_PLAYER_AUTO_SKIP_SERVER_BASE_URL
        val candidates =
            candidateServerBaseUrls(
                configuredBaseUrl = configuredBaseUrl,
                forSubmit = false,
                preferredDefault = if (isDefault) preferredDefaultQueryBaseUrl else null,
            )

        val failures = ArrayList<String>(candidates.size)
        for ((index, baseUrl) in candidates.withIndex()) {
            val attempt = querySkipSegmentsOnce(baseUrl = baseUrl, bvid = bvid, cid = cid, forceRefresh = forceRefresh)
            if (!attempt.isRetryableFailure) {
                if (isDefault) preferredDefaultQueryBaseUrl = baseUrl
                val result = attempt.result
                return if (index > 0) result.annotate("retry_fallback_node") else result
            }
            failures.add(attempt.result.detail ?: "base=$baseUrl error")
            if (index + 1 < candidates.size) {
                AppLog.w(
                    TAG,
                    "skipSegments retryable failure on base=$baseUrl, retry next=${candidates[index + 1]} " +
                        "bvid=$bvid ${requestScopeLabel(cid)} detail=${attempt.result.detail.orEmpty()}",
                )
            }
        }
        return FetchResult(state = FetchState.ERROR, detail = failures.joinToString("; "))
    }

    private suspend fun querySkipSegmentsOnce(baseUrl: String, bvid: String, cid: Long?, forceRefresh: Boolean): RequestAttempt {
        val url = buildSkipSegmentsUrl(baseUrl = baseUrl, bvid = bvid, cid = cid)
        return runCatching {
            BiliClient.requestStringResponse(
                url = url,
                method = "GET",
                headers = sponsorBlockRequestHeaders(forceRefresh = forceRefresh),
                noCookies = true,
            )
        }.fold(
            onSuccess = { response ->
                when {
                    response.code == 404 && isHtmlErrorBody(response.body) ->
                        RequestAttempt(
                            result =
                                FetchResult(
                                    state = FetchState.ERROR,
                                    detail = "${requestDetail(cid = cid, baseUrl = baseUrl)} http_404_html",
                                ),
                            isRetryableFailure = true,
                        )

                    response.code == 404 ->
                        RequestAttempt(
                            result =
                                FetchResult(
                                    state = FetchState.NOT_FOUND,
                                    detail = requestDetail(cid = cid, baseUrl = baseUrl),
                                ),
                            isRetryableFailure = false,
                        )

                    !response.isSuccessful ->
                        RequestAttempt(
                            result =
                                FetchResult(
                                    state = FetchState.ERROR,
                                    detail = "${requestDetail(cid = cid, baseUrl = baseUrl)} http_${response.code}",
                                ),
                            isRetryableFailure = isRetryableHttpCode(response.code),
                        )

                    else ->
                        runCatching { parseSkipSegments(response.body) }
                            .fold(
                                onSuccess = { parsed ->
                                    RequestAttempt(
                                        result =
                                            FetchResult(
                                                state = FetchState.SUCCESS,
                                                segments = parsed,
                                                detail = requestDetail(cid = cid, baseUrl = baseUrl),
                                            ),
                                        isRetryableFailure = false,
                                    )
                                },
                                onFailure = { t ->
                                    RequestAttempt(
                                        result =
                                            FetchResult(
                                                state = FetchState.ERROR,
                                                detail = "${requestDetail(cid = cid, baseUrl = baseUrl)} parse:${t.message.orEmpty()}",
                                            ),
                                        isRetryableFailure = true,
                                    )
                                },
                            )
                }
            },
            onFailure = { t ->
                RequestAttempt(
                    result =
                        FetchResult(
                            state = FetchState.ERROR,
                            detail = "${requestDetail(cid = cid, baseUrl = baseUrl)} ${t.javaClass.simpleName}:${t.message.orEmpty()}",
                        ),
                    isRetryableFailure = isRetryableNetworkFailure(t),
                )
            },
        )
    }

    private fun logResult(bvid: String, cid: Long, result: FetchResult) {
        val detail = result.detail?.takeIf { it.isNotBlank() } ?: "-"
        AppLog.i(TAG, "skipSegments bvid=$bvid cid=$cid state=${result.state.name.lowercase()} count=${result.segments.size} detail=$detail")
    }

    private fun logSubmitResult(bvid: String, cid: Long, result: SubmitResult) {
        val detail = result.detail?.takeIf { it.isNotBlank() } ?: "-"
        AppLog.i(
            TAG,
            "submitSkipSegments bvid=$bvid cid=$cid state=${result.state.name.lowercase()} " +
                "http=${result.httpCode} count=${result.segments.size} detail=$detail",
        )
    }

    private fun requestScopeLabel(cid: Long?): String = if (cid != null && cid > 0L) "cid=$cid" else "cid=all"

    private fun requestDetail(cid: Long?, baseUrl: String): String = "${requestScopeLabel(cid)} base=$baseUrl"

    private fun FetchResult.annotate(label: String): FetchResult {
        if (label.isBlank()) return this
        val detailText = detail?.takeIf { it.isNotBlank() }
        return copy(detail = if (detailText == null) label else "$label; $detailText")
    }

    private fun buildSkipSegmentsUrl(baseUrl: String, bvid: String, cid: Long?): String =
        buildString {
            append(baseUrl)
            append("/api/skipSegments?videoID=")
            append(bvid)
            if (cid != null && cid > 0L) {
                append("&cid=")
                append(cid)
            }
        }

    private fun isRetryableNetworkFailure(t: Throwable): Boolean = t is IOException

    internal fun isRetryableHttpCode(code: Int): Boolean = code == 429 || code in 500..599

    internal fun isHtmlErrorBody(body: String): Boolean {
        val trimmed = body.trimStart()
        if (trimmed.isEmpty()) return false
        return trimmed.startsWith("<!doctype html", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true)
    }

    internal fun sponsorBlockRequestHeaders(forceRefresh: Boolean = false): Map<String, String> =
        buildMap {
            put("Origin", PROJECT_URL)
            put("Referer", PROJECT_URL)
            put("X-Ext-Version", "${BuildConfig.APPLICATION_ID}/${BuildConfig.VERSION_NAME}")
            if (forceRefresh) put("X-Skip-Cache", "1")
        }

    internal fun buildSubmitSkipSegmentsJson(
        bvid: String,
        cid: Long,
        userId: String,
        userAgent: String,
        videoDurationMs: Long,
        segments: List<SubmitSegment>,
    ): JSONObject =
        JSONObject()
            .put("videoID", bvid)
            .put("cid", cid.toString())
            .put("userID", userId)
            .put("userAgent", userAgent)
            .put("videoDuration", videoDurationMs.coerceAtLeast(0L) / 1000.0)
            .put(
                "segments",
                JSONArray().also { arr ->
                    for (segment in segments) {
                        arr.put(
                            JSONObject()
                                .put(
                                    "segment",
                                    JSONArray()
                                        .put(segment.startMs.coerceAtLeast(0L) / 1000.0)
                                        .put(segment.endMs.coerceAtLeast(0L) / 1000.0),
                                )
                                .put("category", segment.category.trim())
                                .put("actionType", segment.actionType.trim()),
                        )
                    }
                },
            )

    internal fun parseSubmitResponse(raw: String): List<SubmittedSegment> {
        val arr = JSONArray(raw)
        val out = ArrayList<SubmittedSegment>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val uuid = obj.optString("UUID", "").trim().takeIf { it.isNotBlank() }
            val category = obj.optString("category", "").trim().takeIf { it.isNotBlank() }
            val segmentArr = obj.optJSONArray("segment") ?: continue
            if (segmentArr.length() < 2) continue
            val startSec = segmentArr.optDouble(0, Double.NaN)
            val endSec = segmentArr.optDouble(1, Double.NaN)
            if (!startSec.isFinite() || !endSec.isFinite()) continue
            out.add(
                SubmittedSegment(
                    uuid = uuid,
                    startMs = (startSec * 1000.0).toLong().coerceAtLeast(0L),
                    endMs = (endSec * 1000.0).toLong().coerceAtLeast(0L),
                    category = category,
                ),
            )
        }
        return out
    }

    private fun extractErrorMessage(raw: String): String {
        val text = raw.trim()
        if (text.isBlank()) return ""
        val obj = runCatching { JSONObject(text) }.getOrNull()
        val message =
            obj?.optString("message", "")?.trim()?.takeIf { it.isNotBlank() }
                ?: obj?.optString("error", "")?.trim()?.takeIf { it.isNotBlank() }
        return message ?: text.take(200)
    }

    internal fun parseSkipSegments(raw: String): List<Segment> {
        val arr = JSONArray(raw)
        val items = ArrayList<RawSegment>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val category = obj.optString("category", "").trim().takeIf { it.isNotBlank() }
            val actionType = obj.optString("actionType", "").trim().takeIf { it.isNotBlank() }
            val uuid = obj.optString("UUID", "").trim().takeIf { it.isNotBlank() }
            val cid = obj.optString("cid", "").trim().takeIf { it.isNotBlank() }
            val segmentArr = obj.optJSONArray("segment") ?: continue
            if (segmentArr.length() < 2) continue
            val startSec = segmentArr.optDouble(0, Double.NaN)
            val endSec = segmentArr.optDouble(1, Double.NaN)
            items.add(
                RawSegment(
                    cid = cid,
                    category = category,
                    uuid = uuid,
                    actionType = actionType,
                    startSec = startSec,
                    endSec = endSec,
                ),
            )
        }
        return normalizeSegments(items)
    }

    internal fun normalizeSegments(items: List<RawSegment>): List<Segment> {
        val out = ArrayList<Segment>(items.size)
        for (item in items) {
            if (!item.startSec.isFinite() || !item.endSec.isFinite()) continue
            val startMs = (item.startSec * 1000.0).toLong().coerceAtLeast(0L)
            val endMs = (item.endSec * 1000.0).toLong().coerceAtLeast(0L)
            val isPoi = isPoiSegment(category = item.category, actionType = item.actionType)
            if (isPoi) {
                if (endMs < startMs) continue
            } else if (endMs <= startMs) {
                continue
            }
            out.add(
                Segment(
                    cid = item.cid?.trim()?.toLongOrNull(),
                    startMs = startMs,
                    endMs = endMs,
                    category = item.category,
                    uuid = item.uuid,
                    actionType = item.actionType,
                ),
            )
        }
        return out
    }

    internal fun pickSegmentsForCid(segments: List<Segment>, cid: Long): List<Segment> {
        val exact = segments.filter { it.cid == cid }
        if (exact.isNotEmpty()) return exact

        // Older servers omit CIDs entirely. A known CID for another part is never a match.
        return if (segments.all { it.cid == null }) segments else emptyList()
    }

    internal fun isPoiSegment(category: String?, actionType: String?): Boolean {
        val normalizedAction = actionType?.trim().orEmpty()
        if (normalizedAction.equals(ACTION_POI, ignoreCase = true)) return true
        return category?.trim().equals("poi_highlight", ignoreCase = true)
    }
}
