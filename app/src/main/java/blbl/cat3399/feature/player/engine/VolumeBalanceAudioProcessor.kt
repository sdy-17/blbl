package blbl.cat3399.feature.player.engine

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import blbl.cat3399.core.api.video.VideoAudioLoudness
import blbl.cat3399.feature.player.AudioBalanceLevel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

@UnstableApi
internal class VolumeBalanceAudioProcessor(
    level: AudioBalanceLevel = AudioBalanceLevel.Off,
) : BaseAudioProcessor() {
    @Volatile
    private var requestedLevel: AudioBalanceLevel = level

    @Volatile
    private var requestedLoudness: VideoAudioLoudness? = null

    private val requestedResetEpoch = AtomicInteger(0)

    private var appliedLevel: AudioBalanceLevel = level
    private var appliedLoudness: VideoAudioLoudness? = null
    private var appliedResetEpoch: Int = 0
    private var params: Params = paramsFor(level)

    private var calibratedFormat = AudioProcessor.AudioFormat.NOT_SET
    private var signalAccumulatedSec: Double = 0.0
    private var calibrationSumSquares: Double = 0.0
    private var calibrationSampleCount: Long = 0L
    private var programMeanSquare: Double? = null
    private var currentGain: Float = initialGainLinear(params, null)
    private var previousAppliedGain: Float = currentGain

    fun setLevel(level: AudioBalanceLevel) {
        requestedLevel = level
    }

    fun setProgramLoudness(loudness: VideoAudioLoudness?, resetState: Boolean) {
        requestedLoudness = loudness
        if (resetState) {
            requestedResetEpoch.incrementAndGet()
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return

        val size = inputBuffer.remaining()
        val out = replaceOutputBuffer(size)
        out.order(ByteOrder.nativeOrder())

        val currentLevel = requestedLevel
        val currentLoudness = requestedLoudness
        val resetEpoch = requestedResetEpoch.get()
        val levelChanged = currentLevel != appliedLevel
        val resetRequested = resetEpoch != appliedResetEpoch
        if (levelChanged || resetRequested) {
            appliedLevel = currentLevel
            appliedLoudness = currentLoudness
            appliedResetEpoch = resetEpoch
            params = paramsFor(currentLevel)
            resetAdaptiveState()
        } else if (currentLoudness != appliedLoudness) {
            appliedLoudness = currentLoudness
        }

        if (currentLevel == AudioBalanceLevel.Off || outputAudioFormat == AudioProcessor.AudioFormat.NOT_SET) {
            out.put(inputBuffer)
            out.flip()
            return
        }

        val p = params
        val inputEncoding = inputAudioFormat.encoding
        val bytesPerSample =
            when (inputEncoding) {
                C.ENCODING_PCM_FLOAT -> 4
                else -> 2
            }

        val inBuf = inputBuffer.duplicate().order(ByteOrder.nativeOrder())
        val startPos = inBuf.position()
        val endPos = inBuf.limit()

        val sampleCount = (endPos - startPos) / bytesPerSample
        if (sampleCount <= 0) {
            out.put(inputBuffer)
            out.flip()
            return
        }

        var sumSquares = 0.0
        var peakAbs = 0.0
        when (inputEncoding) {
            C.ENCODING_PCM_FLOAT -> {
                while (inBuf.remaining() >= 4) {
                    val f = inBuf.getFloat().toDouble()
                    val a = abs(f)
                    peakAbs = max(peakAbs, a)
                    sumSquares += f * f
                }
            }

            else -> {
                while (inBuf.remaining() >= 2) {
                    val s = inBuf.getShort()
                    val v = s.toDouble() / 32768.0
                    val a = abs(v)
                    peakAbs = max(peakAbs, a)
                    sumSquares += v * v
                }
            }
        }
        val meanSquare = (sumSquares / sampleCount.toDouble()).coerceAtLeast(0.0)
        val rms = sqrt(meanSquare)
        val rmsDb = if (rms > 0.0) (20.0 * log10(rms)) else -120.0

        val sr = (inputAudioFormat.sampleRate.takeIf { it > 0 } ?: 48_000).coerceAtLeast(8_000)
        val ch = inputAudioFormat.channelCount.takeIf { it > 0 } ?: 2
        val frameCount = max(1, sampleCount / ch)
        val dtSec = frameCount.toDouble() / sr.toDouble()

        if (rmsDb > p.silenceGateDb) {
            signalAccumulatedSec += dtSec
            if (programMeanSquare == null) {
                calibrationSumSquares += sumSquares
                calibrationSampleCount += sampleCount.toLong()
                if (signalAccumulatedSec >= p.calibrationSignalSec && calibrationSampleCount > 0L) {
                    programMeanSquare = calibrationSumSquares / calibrationSampleCount.toDouble()
                }
            } else {
                val prev = programMeanSquare ?: meanSquare
                val a = alphaForTimeConstant(dtSec, p.programIntegrationSec)
                programMeanSquare = prev + (a * (meanSquare - prev))
            }
        }

        val anchorDb = metadataAnchorGainDb(p, appliedLoudness)
        val desiredGainDb =
            when {
                anchorDb != null -> {
                    val measuredProgram = programMeanSquare
                    if (measuredProgram == null) {
                        anchorDb
                    } else {
                        val programRms = sqrt(measuredProgram.coerceAtLeast(MIN_MEAN_SQUARE))
                        val programRmsDb = 20.0 * log10(programRms)
                        val adaptiveDb = TARGET_RMS_DB - programRmsDb
                        adaptiveDb
                            .coerceIn(anchorDb - p.metadataDriftDb, anchorDb + p.metadataDriftDb)
                            .coerceIn(p.minGainDb, p.maxGainDb)
                    }
                }

                programMeanSquare != null -> {
                    val programRms = sqrt((programMeanSquare ?: MIN_MEAN_SQUARE).coerceAtLeast(MIN_MEAN_SQUARE))
                    val programRmsDb = 20.0 * log10(programRms)
                    (TARGET_RMS_DB - programRmsDb).coerceIn(p.minGainDb, p.maxGainDb)
                }

                calibrationSampleCount > 0L -> {
                    val runningRms = sqrt((calibrationSumSquares / calibrationSampleCount.toDouble()).coerceAtLeast(MIN_MEAN_SQUARE))
                    val runningRmsDb = 20.0 * log10(runningRms)
                    (TARGET_RMS_DB - runningRmsDb).coerceIn(p.minGainDb, p.maxGainDb)
                }

                else -> p.startupGainDb
            }
        val desiredGainLinear = dbToLinear(desiredGainDb)

        val peakSafeGain =
            if (peakAbs > 0.0) {
                (LIMITER_CEILING / peakAbs).toFloat()
            } else {
                Float.POSITIVE_INFINITY
            }

        val desired = min(desiredGainLinear, peakSafeGain)
        val tau = if (desired < currentGain) p.gainAttackSec else p.gainReleaseSec
        val gainAlpha = alphaForTimeConstant(dtSec, tau).toFloat()
        currentGain = (currentGain + gainAlpha * (desired - currentGain)).coerceIn(p.minGainLinear, p.maxGainLinear)
        if (peakSafeGain.isFinite() && peakSafeGain < currentGain) {
            currentGain = peakSafeGain
        }

        val startGain = previousAppliedGain
        val endGain = currentGain
        val gainStep = (endGain - startGain) / frameCount.toFloat()
        inBuf.position(startPos)
        when (inputEncoding) {
            C.ENCODING_PCM_FLOAT -> {
                var frame = 0
                while (inBuf.remaining() >= 4 * ch) {
                    val gain = startGain + gainStep * (frame + 1)
                    var c = 0
                    while (c < ch) {
                        val f = inBuf.getFloat()
                        out.putFloat(softLimit(f * gain))
                        c++
                    }
                    frame++
                }
                while (inBuf.remaining() >= 4) {
                    out.putFloat(softLimit(inBuf.getFloat() * endGain))
                }
            }

            else -> {
                var frame = 0
                while (inBuf.remaining() >= 2 * ch) {
                    val gain = startGain + gainStep * (frame + 1)
                    var c = 0
                    while (c < ch) {
                        val s = inBuf.getShort().toFloat() / 32768.0f
                        val limited = softLimit(s * gain)
                        val scaled = (limited * 32767.0f).roundToInt()
                        val clipped = scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        out.putShort(clipped.toShort())
                        c++
                    }
                    frame++
                }
                while (inBuf.remaining() >= 2) {
                    val s = inBuf.getShort().toFloat() / 32768.0f
                    val limited = softLimit(s * endGain)
                    val scaled = (limited * 32767.0f).roundToInt()
                    out.putShort(scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                }
            }
        }
        previousAppliedGain = endGain

        inputBuffer.position(endPos)
        out.flip()
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_FLOAT,
            -> inputAudioFormat
            else -> AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun onFlush() {
        // Media3 also flushes on seeks. Keep the learned gain for the same PCM format unless a new program requested reset.
        val resetEpoch = requestedResetEpoch.get()
        val formatChanged = inputAudioFormat != calibratedFormat
        val resetRequested = resetEpoch != appliedResetEpoch
        if (formatChanged || resetRequested) {
            calibratedFormat = inputAudioFormat
            appliedLevel = requestedLevel
            appliedLoudness = requestedLoudness
            appliedResetEpoch = resetEpoch
            params = paramsFor(appliedLevel)
            resetAdaptiveState()
        }
    }

    override fun onReset() {
        calibratedFormat = AudioProcessor.AudioFormat.NOT_SET
        appliedLevel = requestedLevel
        appliedLoudness = requestedLoudness
        appliedResetEpoch = requestedResetEpoch.get()
        params = paramsFor(appliedLevel)
        resetAdaptiveState()
    }

    private fun resetAdaptiveState() {
        signalAccumulatedSec = 0.0
        calibrationSumSquares = 0.0
        calibrationSampleCount = 0L
        programMeanSquare = null
        currentGain = initialGainLinear(params, appliedLoudness)
        previousAppliedGain = currentGain
    }

    private data class Params(
        val startupGainDb: Double,
        val maxGainDb: Double,
        val minGainDb: Double,
        val metadataDriftDb: Double,
        val silenceGateDb: Double,
        val calibrationSignalSec: Double,
        val programIntegrationSec: Double,
        val gainAttackSec: Double,
        val gainReleaseSec: Double,
        val startupGainLinear: Float,
        val maxGainLinear: Float,
        val minGainLinear: Float,
    )

    internal companion object {
        // -16 LUFS aligns closely with -18 dBFS unweighted RMS for typical speech/video programs,
        // keeping metadata-guided videos and adaptive fallback videos at consistent perceived loudness.
        internal const val TARGET_LUFS = -16.0
        internal const val TARGET_RMS_DB = -18.0
        private const val IJK_TARGET_LUFS = -18.0

        private const val SOFT_KNEE_THRESHOLD = 0.90f
        private const val SOFT_KNEE_CEILING = 0.99f
        private const val LIMITER_CEILING = 0.96f
        private const val MIN_MEAN_SQUARE = 1.0e-12

        internal fun metadataAnchorGainDb(
            level: AudioBalanceLevel,
            loudness: VideoAudioLoudness?,
        ): Double? = metadataAnchorGainDb(paramsFor(level), loudness)

        internal fun softLimit(sample: Float): Float {
            if (!sample.isFinite()) return 0.0f
            val a = abs(sample)
            if (a <= SOFT_KNEE_THRESHOLD) return sample
            val headroom = (SOFT_KNEE_CEILING - SOFT_KNEE_THRESHOLD).toDouble()
            val excess = (a - SOFT_KNEE_THRESHOLD).toDouble() / headroom
            val limited = (SOFT_KNEE_THRESHOLD + headroom * tanh(excess)).toFloat()
            return if (sample >= 0.0f) limited else -limited
        }

        private fun metadataAnchorGainDb(
            p: Params,
            loudness: VideoAudioLoudness?,
        ): Double? {
            if (loudness == null) return null
            if (p.maxGainDb == 0.0 && p.minGainDb == 0.0) return null
            return (TARGET_LUFS - loudness.measuredI).coerceIn(p.minGainDb, p.maxGainDb)
        }

        private fun initialGainLinear(
            p: Params,
            loudness: VideoAudioLoudness?,
        ): Float {
            val anchor = metadataAnchorGainDb(p, loudness)
            return if (anchor != null) dbToLinear(anchor) else p.startupGainLinear
        }

        private fun paramsFor(level: AudioBalanceLevel): Params {
            val startupGainDb =
                when (level) {
                    AudioBalanceLevel.High -> -1.5
                    AudioBalanceLevel.Medium -> -1.0
                    AudioBalanceLevel.Low -> -0.5
                    AudioBalanceLevel.Off -> 0.0
                }
            val maxGainDb =
                when (level) {
                    AudioBalanceLevel.High -> 14.0
                    AudioBalanceLevel.Medium -> 9.0
                    AudioBalanceLevel.Low -> 5.0
                    AudioBalanceLevel.Off -> 0.0
                }
            val minGainDb =
                when (level) {
                    AudioBalanceLevel.High -> -18.0
                    AudioBalanceLevel.Medium -> -14.0
                    AudioBalanceLevel.Low -> -10.0
                    AudioBalanceLevel.Off -> 0.0
                }
            val metadataDriftDb =
                when (level) {
                    AudioBalanceLevel.High -> 5.0
                    AudioBalanceLevel.Medium -> 4.0
                    AudioBalanceLevel.Low -> 3.0
                    AudioBalanceLevel.Off -> 0.0
                }
            val silenceGateDb =
                when (level) {
                    AudioBalanceLevel.High -> -56.0
                    AudioBalanceLevel.Medium -> -54.0
                    AudioBalanceLevel.Low -> -50.0
                    AudioBalanceLevel.Off -> -120.0
                }
            val calibrationSignalSec =
                when (level) {
                    AudioBalanceLevel.High -> 0.4
                    AudioBalanceLevel.Medium -> 0.6
                    AudioBalanceLevel.Low -> 0.8
                    AudioBalanceLevel.Off -> 0.0
                }
            val programIntegrationSec =
                when (level) {
                    AudioBalanceLevel.High -> 4.5
                    AudioBalanceLevel.Medium -> 6.0
                    AudioBalanceLevel.Low -> 8.0
                    AudioBalanceLevel.Off -> 0.0
                }
            val attackSec =
                when (level) {
                    AudioBalanceLevel.High -> 0.5
                    AudioBalanceLevel.Medium -> 0.8
                    AudioBalanceLevel.Low -> 1.2
                    AudioBalanceLevel.Off -> 0.05
                }
            val releaseSec =
                when (level) {
                    AudioBalanceLevel.High -> 2.5
                    AudioBalanceLevel.Medium -> 3.5
                    AudioBalanceLevel.Low -> 4.5
                    AudioBalanceLevel.Off -> 1.20
                }

            return Params(
                startupGainDb = startupGainDb,
                maxGainDb = maxGainDb,
                minGainDb = minGainDb,
                metadataDriftDb = metadataDriftDb,
                silenceGateDb = silenceGateDb,
                calibrationSignalSec = calibrationSignalSec,
                programIntegrationSec = programIntegrationSec,
                gainAttackSec = attackSec,
                gainReleaseSec = releaseSec,
                startupGainLinear = dbToLinear(startupGainDb),
                maxGainLinear = dbToLinear(maxGainDb),
                minGainLinear = dbToLinear(minGainDb),
            )
        }

        private fun dbToLinear(db: Double): Float {
            if (!db.isFinite()) return 1.0f
            return 10.0.pow(db / 20.0).toFloat()
        }

        private fun alphaForTimeConstant(dtSec: Double, tauSec: Double): Double {
            if (!dtSec.isFinite() || !tauSec.isFinite()) return 1.0
            if (dtSec <= 0.0) return 0.0
            if (tauSec <= 0.0) return 1.0
            val a = 1.0 - exp(-dtSec / tauSec)
            return a.coerceIn(0.0, 1.0)
        }
    }
}

internal fun ijkAudioBalanceVolumeLinear(
    level: AudioBalanceLevel,
    loudness: VideoAudioLoudness?,
): Float {
    if (level == AudioBalanceLevel.Off || loudness == null) return 1.0f
    val minGainDb =
        when (level) {
            AudioBalanceLevel.High -> -18.0
            AudioBalanceLevel.Medium -> -14.0
            AudioBalanceLevel.Low -> -10.0
            AudioBalanceLevel.Off -> 0.0
        }
    val gainDb = (-18.0 - loudness.measuredI).coerceIn(minGainDb, 0.0)
    return 10.0.pow(gainDb / 20.0).toFloat().coerceIn(0.12f, 1.0f)
}
