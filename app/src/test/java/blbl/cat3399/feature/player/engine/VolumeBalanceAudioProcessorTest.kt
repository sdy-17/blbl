package blbl.cat3399.feature.player.engine

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import blbl.cat3399.feature.player.AudioBalanceLevel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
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

    private fun format(sampleRate: Int = 8_000) =
        AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT)

    private fun processor(level: AudioBalanceLevel = AudioBalanceLevel.High, sampleRate: Int = 8_000) =
        VolumeBalanceAudioProcessor(level).apply {
            configure(format(sampleRate))
            flush()
        }

    private fun nextSample(processor: VolumeBalanceAudioProcessor): Int {
        val input = ByteBuffer.allocateDirect(800 * 2).order(ByteOrder.nativeOrder())
        repeat(800) { input.putShort(INPUT_SAMPLE.toShort()) }
        input.flip()
        processor.queueInput(input)
        return processor.output.short.toInt()
    }

    private companion object {
        const val INPUT_SAMPLE = 16_000
    }
}
