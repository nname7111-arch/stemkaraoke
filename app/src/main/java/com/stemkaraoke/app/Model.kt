package com.stemkaraoke.app

import java.util.Locale

data class KWord(val text: String, val start: Double, val end: Double)

data class KLine(val words: List<KWord>) {
    val start: Double get() = words.first().start
    val end: Double get() = words.last().end
    val text: String get() = words.joinToString(" ") { it.text }
    fun shift(d: Double) = KLine(words.map { KWord(it.text, maxOf(0.0, it.start + d), maxOf(0.0, it.end + d)) })
}

data class KStyle(
    val font: String = "Roboto",
    val bold: Boolean = true,
    val size: Int = 90,
    val outlineW: Int = 4,
    val posY: Float = 0.78f,
    val sung: Long = 0xFFFFD400,
    val unsung: Long = 0xFFFFFFFF,
    val outline: Long = 0xFF000000,
    val bgMode: String = "color", // green | color | image | video
    val bgColor: Long = 0xFF101820,
    val resolution: Int = 720,
    val withAudio: Boolean = true,
)

data class ModelInfo(
    val id: String,
    val name: String,
    val note: String,
    val onnx: String,
    val vocab: String,
    val sizeMB: Int,
)

val GREEN_KEY = 0xFF00B140L

val FONTS = listOf("Roboto", "Noto Serif", "Noto Sans Mono")

val PALETTE = listOf<Long>(
    0xFFFFFFFF, 0xFF000000, 0xFFFFD400, 0xFFFF3B30, 0xFFFF9500, 0xFF34C759,
    0xFF00C7FF, 0xFF0A84FF, 0xFFBF5AF2, 0xFFFF2D92, 0xFF101820, 0xFF00B140,
)

val DEMO = listOf(
    KLine(listOf(KWord("Karaoke", 0.0, 1.0), KWord("tiếng", 1.0, 2.0), KWord("Việt", 2.0, 3.0))),
    KLine(listOf(KWord("Hát", 3.5, 4.5), KWord("thật", 4.5, 5.5), KWord("hay", 5.5, 6.5))),
)

fun ts(t: Double): String {
    val m = (t / 60).toInt()
    val s = t - m * 60
    return String.format(Locale.US, "%02d:%05.2f", m, s)
}

fun clock(t: Double): String {
    val s = t.toInt()
    return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}

fun toLrc(lines: List<KLine>): String =
    lines.joinToString("\n") { "[${ts(it.start)}]${it.text}" }

/** Dòng nào đang hiện ở ô (slot) 0 hoặc 1 tại thời điểm t. */
fun slotLine(ls: List<KLine>, slot: Int, t: Double): Int {
    var prevEnd = 0.0
    var i = slot
    while (i < ls.size) {
        val ds = minOf(maxOf(prevEnd + 0.05, ls[i].start - 2.5, 0.0), ls[i].start)
        val de = ls[i].end + 0.5
        if (t in ds..de) return i
        prevEnd = de
        i += 2
    }
    return -1
}
