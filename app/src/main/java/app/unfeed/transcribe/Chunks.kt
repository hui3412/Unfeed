package app.unfeed.transcribe

import kotlin.math.sqrt

const val SAMPLE_RATE = 16_000

/**
 * Cuts speech into pieces of at most [maxSeconds], at the quietest moment available.
 * Whisper listens to 30 seconds at a time, and giving each piece its own language detection
 * is what makes a message that switches between French and English work.
 */
fun splitAtSilence(pcm: FloatArray, maxSeconds: Int = 24, minSeconds: Int = 8): List<IntRange> {
    val window = SAMPLE_RATE / 10
    val out = mutableListOf<IntRange>()
    var start = 0
    while (pcm.size - start > maxSeconds * SAMPLE_RATE) {
        var best = start + maxSeconds * SAMPLE_RATE
        var quietest = Float.MAX_VALUE
        var at = start + minSeconds * SAMPLE_RATE
        while (at + window <= start + maxSeconds * SAMPLE_RATE) {
            var sum = 0f
            for (i in at until at + window) sum += pcm[i] * pcm[i]
            val loudness = sqrt(sum / window)
            // <= prefers the later of equally quiet places, which gives longer pieces
            if (loudness <= quietest) { quietest = loudness; best = at + window / 2 }
            at += window
        }
        out += start until best
        start = best
    }
    if (pcm.size > start) out += start until pcm.size
    return out
}

/** Whisper invents text for silence, so silent pieces are skipped. */
fun isSilent(pcm: FloatArray, range: IntRange) = range.maxOfOrNull { kotlin.math.abs(pcm[it]) }.let { it == null || it < 0.005f }

/**
 * The most telling sentences of a long text, in their original order. Works offline and in any language,
 * and never invents anything, because it only picks sentences. Null when the text is too short to need it.
 */
fun keyPoints(text: String, count: Int = 3): List<String>? {
    val sentences = text.split(Regex("(?<=[.!?…])\\s+")).map { it.trim() }.filter { it.length > 15 }
    if (sentences.size < 6) return null
    fun words(s: String) = Regex("\\p{L}{4,}").findAll(s.lowercase()).map { it.value }.toList()
    val weight = sentences.flatMap { words(it).toSet() }.groupingBy { it }.eachCount()
    return sentences.withIndex()
        .sortedByDescending { (_, s) -> words(s).let { w -> if (w.isEmpty()) 0.0 else w.sumOf { weight.getValue(it) } / sqrt(w.size.toDouble()) } }
        .take(count).sortedBy { it.index }.map { it.value }
}
