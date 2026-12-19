package blbl.cat3399.feature.player.engine

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import blbl.cat3399.core.api.BiliApiSource
import blbl.cat3399.core.api.video.VideoAudioLoudness
import blbl.cat3399.core.api.video.web.WebVideoMapper
import blbl.cat3399.feature.player.AudioBalanceLevel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeBalanceAudioProcessorTest {
    @Test
    fun seekAfterCalibrationMatchesUninterruptedPlayback() {
        val uninterrupted = processor()
        val seeking = processor()
        repeat(180) { block ->
            when (block) {
                150 -> {
                    // A decoder may announce the same PCM format again after a seek.
                    seeking.configure(format())
                    seeking.flush()
                }
                160 -> seeking.flush()
            }
            val expected = nextSample(uninterrupted)
            if (block == 149) assertTrue(expected < INPUT_SAMPLE / 2)
            assertEquals("PCM block $block", expected, nextSample(seeking))
        }
    }

    @Test
    fun seekWhileCalibratingKeepsSignalAlreadyMeasured() {
        val uninterrupted = processor()
        val seeking = processor()
        repeat(30) { block ->
            if (block == 10) seeking.flush()
            assertEquals("PCM block $block", nextSample(uninterrupted), nextSample(seeking))
        }
    }

    @Test
    fun fullResetStartsFreshEvenWithSameFormat() {
        val used = processor()
        repeat(150) { nextSample(used) }
        used.reset()
        used.configure(format())
        used.flush()
        assertEquals(nextSample(processor()), nextSample(used))
    }

    @Test
    fun formatChangeTakesEffectOnFlush() {
        val used = processor()
        val uninterrupted = processor()
        repeat(150) {
            nextSample(used)
            nextSample(uninterrupted)
        }
        used.configure(format(16_000))
        assertEquals(nextSample(uninterrupted), nextSample(used))
        used.flush()
        assertEquals(nextSample(processor(sampleRate = 16_000)), nextSample(used))
    }

    @Test
    fun changingBalanceLevelAppliesToNextBuffer() {
        val used = processor()
        repeat(150) { nextSample(used) }
        used.setLevel(AudioBalanceLevel.Off)
        assertEquals(INPUT_SAMPLE, nextSample(used))
        used.flush()
        assertEquals(INPUT_SAMPLE, nextSample(used))
        used.setLevel(AudioBalanceLevel.Low)
        assertEquals(nextSample(processor(AudioBalanceLevel.Low)), nextSample(used))
    }

    @Test
    fun quietVideoGetsBoostedSubstantiallyWithoutClipping() {
        val proc = processor(AudioBalanceLevel.Medium)
        val quietInput = 600 // ~-34.7 dBFS
        var lastOut = 0
        repeat(120) {
            lastOut = nextSample(proc, quietInput)
        }
        // Medium allows up to +9 dB (~2.8x); quiet signal should be meaningfully lifted.
        assertTrue("Expected boosted sample > ${quietInput * 2}, got $lastOut", lastOut > quietInput * 2)
        // Sudden loud spike after boosting must stay smoothly limited without wraparound.
        val spikeOut = nextSample(proc, 28_000)
        assertTrue("Expected spike smoothly limited, got $spikeOut", spikeOut in 1..Short.MAX_VALUE)
    }

    @Test
    fun metadataLoudnessAppliesImmediatelyOnFirstBlock() {
        val loudProc = processor(AudioBalanceLevel.Medium)
        loudProc.setProgramLoudness(VideoAudioLoudness(measuredI = -8.0), resetState = true)
        val loudOut = nextSample(loudProc, 8_000)

        val quietProc = processor(AudioBalanceLevel.Medium)
        quietProc.setProgramLoudness(VideoAudioLoudness(measuredI = -26.0), resetState = true)
        val quietOut = nextSample(quietProc, 2_000)

        // Loud video (-8 LUFS) gets attenuated (~-8 dB -> ~0.4x); quiet video (-26 LUFS) gets boosted (~+9 dB -> ~2.8x).
        assertTrue("Expected loud first block attenuated (<4500), got $loudOut", loudOut < 4_500)
        assertTrue("Expected quiet first block boosted (>4500), got $quietOut", quietOut > 4_500)
    }

    @Test
    fun newVideoResetClearsPreviousVideoGainEvenWithSameFormat() {
        val proc = processor(AudioBalanceLevel.Medium)
        // Train heavily on a very loud previous video.
        repeat(150) { nextSample(proc, 20_000) }
        val loudTrainedSample = nextSample(proc, 2_000)

        // Switch to a new quiet video with the exact same PCM format and resetAudioBalance=true.
        proc.setProgramLoudness(VideoAudioLoudness(measuredI = -25.0), resetState = true)
        proc.flush()
        val newVideoSample = nextSample(proc, 2_000)

        assertTrue(
            "Expected reset on new video to avoid carrying over previous attenuation ($loudTrainedSample -> $newVideoSample)",
            newVideoSample > loudTrainedSample * 3,
        )
    }

    @Test
    fun ijkVolumeLinearAttenuatesLoudMetadataAndStaysUnityWhenOffOrMissing() {
        assertEquals(1.0f, ijkAudioBalanceVolumeLinear(AudioBalanceLevel.Off, VideoAudioLoudness(-8.0)), 0.0001f)
        assertEquals(1.0f, ijkAudioBalanceVolumeLinear(AudioBalanceLevel.Medium, null), 0.0001f)
        assertEquals(1.0f, ijkAudioBalanceVolumeLinear(AudioBalanceLevel.Medium, VideoAudioLoudness(-24.0)), 0.0001f)
        val loudGain = ijkAudioBalanceVolumeLinear(AudioBalanceLevel.Medium, VideoAudioLoudness(-8.0))
        assertTrue("Expected -10 dB attenuation (~0.316), got $loudGain", loudGain in 0.25f..0.40f)
    }

    @Test
    fun softLimitIsTransparentBelowKneeAndBoundedAbove() {
        assertEquals(0.5f, VolumeBalanceAudioProcessor.softLimit(0.5f), 0.00001f)
        assertEquals(-0.85f, VolumeBalanceAudioProcessor.softLimit(-0.85f), 0.00001f)
        val limited = VolumeBalanceAudioProcessor.softLimit(2.5f)
        assertTrue("Expected soft-limited sample in (0.90, 0.99], got $limited", limited > 0.90f && limited <= 0.99f)
        assertEquals(-limited, VolumeBalanceAudioProcessor.softLimit(-2.5f), 0.00001f)
        assertTrue(abs(VolumeBalanceAudioProcessor.softLimit(Float.NaN)) == 0.0f)
    }

    @Test
    fun webVideoMapperParsesBilibiliVolumeMetadata() {
        val mapper = WebVideoMapper(BiliApiSource.WEB)
        val json =
            JSONObject(
                """{"measured_i":-10.8,"measured_lra":9.2,"measured_tp":1.6,"target_offset":-1,"target_i":-14,"target_tp":-1}""",
            )
        val loudness = mapper.parseAudioLoudness(json)
        assertNotNull(loudness)
        assertEquals(-10.8, loudness!!.measuredI, 0.0001)
        assertEquals(1.6, loudness.measuredTp!!, 0.0001)
        assertEquals(-14.0, loudness.targetI!!, 0.0001)
        assertNull(mapper.parseAudioLoudness(JSONObject("""{"measured_i":999}""")))
        assertNull(mapper.parseAudioLoudness(null))
    }

    private fun format(sampleRate: Int = 8_000) =
        AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT)

    private fun processor(level: AudioBalanceLevel = AudioBalanceLevel.High, sampleRate: Int = 8_000) =
        VolumeBalanceAudioProcessor(level).apply {
            configure(format(sampleRate))
            flush()
        }

    private fun nextSample(processor: VolumeBalanceAudioProcessor, sampleValue: Int = INPUT_SAMPLE): Int {
        val input = ByteBuffer.allocateDirect(800 * 2).order(ByteOrder.nativeOrder())
        repeat(800) { input.putShort(sampleValue.toShort()) }
        input.flip()
        processor.queueInput(input)
        return processor.output.short.toInt()
    }

    private companion object {
        const val INPUT_SAMPLE = 16_000
    }
}
