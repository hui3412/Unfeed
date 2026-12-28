package app.unfeed

import app.unfeed.transcribe.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SpeechTest {
    private fun tone(seconds: Double, rate: Int = SAMPLE_RATE) = FloatArray((seconds * rate).toInt()) { sin(2 * PI * 200 * it / rate).toFloat() * 0.5f }

    @Test fun `cuts in the pause and loses nothing`() {
        val pcm = tone(20.0) + FloatArray(SAMPLE_RATE / 2) + tone(15.0)
        val parts = splitAtSilence(pcm)
        assertEquals(2, parts.size)
        assertEquals(20.25, parts[0].last / SAMPLE_RATE.toDouble(), 0.3)
        assertEquals(pcm.size, parts.sumOf { it.count() })
        assertEquals(parts[0].last + 1, parts[1].first)
    }

    @Test fun `long recordings stay within Whisper's window`() {
        for (s in listOf(0.0, 0.5, 24.0, 24.1, 61.0, 300.0)) {
            val pcm = tone(s); val parts = splitAtSilence(pcm)
            assertEquals(pcm.size, parts.sumOf { it.count() })
            assertTrue(parts.all { it.count() <= 24 * SAMPLE_RATE })
        }
    }

    @Test fun silence() {
        assertTrue(isSilent(FloatArray(100), 0..99)); assertFalse(isSilent(tone(0.1), 0..99))
    }

    @Test fun `resampling keeps length and pitch`() {
        for (rate in listOf(8_000, 16_000, 24_000, 44_100, 48_000)) {
            val out = Resampler(rate).run { tone(2.0, rate).forEach(::add); finish() }
            assertEquals("$rate", 2.0 * SAMPLE_RATE, out.size.toDouble(), 2.0)
            val crossings = (1 until out.size).count { out[it - 1] < 0 && out[it] >= 0 }
            assertEquals("$rate", 400.0, crossings.toDouble(), 3.0)
        }
    }

    @Test fun `key sentences are quotes in order`() {
        val text = "The train leaves at nine tomorrow. Bring your ticket for the train please. It might rain a little bit. " +
            "The train station is near the old library. I had pasta for dinner today. Tell Sam the train time as well. Okay, see you all soon then!"
        val points = keyPoints(text)!!
        assertEquals(3, points.size); assertTrue(points.all { it in text })
        assertEquals(points, points.sortedBy { text.indexOf(it) }); assertTrue(points.count { "train" in it } >= 2)
        assertNull(keyPoints("Short message. Nothing more."))
    }
}
