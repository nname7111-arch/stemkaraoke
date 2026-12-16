package com.stemkaraoke.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.text.Normalizer
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/** Căn lời vào vocal ngay trên máy: wav2vec2-CTC (ONNX) + thuật toán Viterbi CTC. */
object Aligner {

    fun align(
        onnx: File,
        vocabFile: File,
        vocalPath: String,
        lyrics: String,
        progress: (Float, String) -> Unit,
    ): List<KLine> {
        // ---- từ điển
        val meta = JSONObject(vocabFile.readText())
        val vj = meta.getJSONObject("vocab")
        val vocab = HashMap<String, Int>()
        for (k in vj.keys()) vocab[k] = vj.getInt(k)
        val blank = meta.getInt("blank")
        val delim = meta.optString("delim", "|")
        val delimId = vocab[delim]

        // ---- lời -> từ -> ký tự
        val lines = lyrics.lines().map { l -> l.trim().split(Regex("\\s+")).filter { it.isNotEmpty() } }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) throw Exception("Chưa có lời bài hát")
        val flat = ArrayList<String>()
        val wordIds = ArrayList<IntArray>()
        for (l in lines) for (w in l) {
            flat.add(w)
            val norm = Normalizer.normalize(w, Normalizer.Form.NFC)
            val ids = ArrayList<Int>()
            for (ch in norm) {
                val s = ch.toString()
                val id = vocab[s] ?: vocab[s.lowercase()] ?: vocab[s.uppercase()]
                if (id != null && id != blank && s != delim) ids.add(id)
            }
            wordIds.add(ids.toIntArray())
        }
        val targets = ArrayList<Int>()
        val owner = ArrayList<Int>()
        for (wi in flat.indices) {
            val ids = wordIds[wi]
            if (ids.isEmpty()) continue
            if (targets.isNotEmpty() && delimId != null) {
                targets.add(delimId)
                owner.add(-1)
            }
            for (i in ids) {
                targets.add(i)
                owner.add(wi)
            }
        }
        if (targets.isEmpty()) throw Exception("Lời không có ký tự hợp lệ cho mô hình này")

        // ---- âm thanh
        progress(0.02f, "Đang đọc file vocal...")
        val wav = AudioDec.to16kMono(AudioDec.decode(vocalPath))
        if (wav.size < 16000) throw Exception("File vocal quá ngắn")

        // ---- AI nghe vocal
        progress(0.08f, "Đang nạp mô hình AI...")
        val env = OrtEnvironment.getEnvironment()
        val so = OrtSession.SessionOptions()
        so.setIntraOpNumThreads(maxOf(2, Runtime.getRuntime().availableProcessors() / 2))
        val frames = ArrayList<FloatArray>()
        val ftimes = ArrayList<Double>()
        env.createSession(onnx.path, so).use { session ->
            val step = 16000 * 30
            val chunks = (wav.size + step - 1) / step
            for (c in 0 until chunks) {
                val a = c * step
                val b = minOf(wav.size, a + step)
                if (b - a < 1600) continue
                val x = FloatArray(b - a)
                var mean = 0.0
                for (i in x.indices) {
                    x[i] = wav[a + i]
                    mean += x[i]
                }
                mean /= x.size
                var v = 0.0
                for (i in x.indices) {
                    x[i] = (x[i] - mean).toFloat()
                    v += x[i] * x[i]
                }
                val sd = sqrt(v / x.size + 1e-7).toFloat()
                for (i in x.indices) x[i] /= sd
                OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1, x.size.toLong())).use { t ->
                    session.run(mapOf("input" to t)).use { res ->
                        @Suppress("UNCHECKED_CAST")
                        val logits = res.get(0).value as Array<Array<FloatArray>>
                        val rows = logits[0]
                        for (k in rows.indices) {
                            frames.add(logSoftmax(rows[k]))
                            ftimes.add(a / 16000.0 + k * 0.02)
                        }
                    }
                }
                progress(0.1f + 0.75f * (c + 1) / chunks, "AI đang nghe vocal... ${(c + 1)}/$chunks")
            }
        }
        if (frames.isEmpty()) throw Exception("Không đọc được dữ liệu âm thanh")

        // ---- khớp lời
        progress(0.9f, "Đang khớp lời vào thời gian...")
        val spans = ctcAlign(frames, targets.toIntArray(), blank)
        val T = frames.size
        val n = flat.size
        val st = DoubleArray(n) { Double.NaN }
        val en = DoubleArray(n) { Double.NaN }
        for (k in spans.indices) {
            val ow = owner[k]
            if (ow < 0) continue
            val s = ftimes[minOf(spans[k][0], T - 1)]
            val e = ftimes[minOf(spans[k][1] - 1, T - 1)] + 0.02
            if (st[ow].isNaN()) {
                st[ow] = s
                en[ow] = e
            } else {
                en[ow] = e
            }
        }
        var last = 0.0
        for (i in 0 until n) {
            if (st[i].isNaN()) {
                st[i] = last
                en[i] = last
            } else {
                last = en[i]
            }
        }
        val out = ArrayList<KLine>()
        var idx = 0
        for (l in lines) {
            val ids = (idx until idx + l.size).toList()
            idx += l.size
            for ((k, i) in ids.withIndex()) {
                if (k < ids.size - 1) {
                    val nxt = st[ids[k + 1]]
                    en[i] = if (nxt - en[i] in 0.0..0.8) nxt else en[i] + 0.25
                } else {
                    en[i] += 0.25
                }
                en[i] = maxOf(en[i], st[i])
            }
            out.add(KLine(ids.map { KWord(flat[it], st[it], en[it]) }))
        }
        progress(1f, "Xong")
        return out
    }

    private fun logSoftmax(row: FloatArray): FloatArray {
        var mx = row[0]
        for (v in row) if (v > mx) mx = v
        var sum = 0.0
        for (v in row) sum += exp((v - mx).toDouble())
        val lse = mx + ln(sum).toFloat()
        return FloatArray(row.size) { row[it] - lse }
    }

    /** Viterbi CTC. Trả về [start, end) khung hình cho từng token. */
    fun ctcAlign(lp: List<FloatArray>, targets: IntArray, blank: Int): List<IntArray> {
        val T = lp.size
        val N = targets.size
        val S = 2 * N + 1
        if (T.toLong() * S > 450_000_000L) throw Exception("Bài hát/lời quá dài để khớp một lần")
        val ext = IntArray(S) { if (it % 2 == 0) blank else targets[it / 2] }
        val skip = BooleanArray(S) { it >= 3 && it % 2 == 1 && ext[it] != ext[it - 2] }
        val neg = -1e30f
        var alpha = FloatArray(S) { neg }
        var next = FloatArray(S)
        alpha[0] = lp[0][ext[0]]
        alpha[1] = lp[0][ext[1]]
        val bp = ByteArray(T * S)
        for (t in 1 until T) {
            val row = lp[t]
            val base = t * S
            for (s in 0 until S) {
                var best = alpha[s]
                var k = 0
                if (s >= 1 && alpha[s - 1] > best) {
                    best = alpha[s - 1]
                    k = 1
                }
                if (skip[s] && alpha[s - 2] > best) {
                    best = alpha[s - 2]
                    k = 2
                }
                next[s] = best + row[ext[s]]
                bp[base + s] = k.toByte()
            }
            val tmp = alpha
            alpha = next
            next = tmp
        }
        var s = if (alpha[S - 1] >= alpha[S - 2]) S - 1 else S - 2
        if (alpha[s] < -1e20f) throw Exception("Vocal quá ngắn so với lời (không đủ khung hình để khớp)")
        val path = IntArray(T)
        path[T - 1] = s
        for (t in T - 1 downTo 1) {
            s -= bp[t * S + s].toInt()
            path[t - 1] = s
        }
        val first = IntArray(N) { -1 }
        val lastF = IntArray(N) { -1 }
        for (t in 0 until T) {
            val p = path[t]
            if (p % 2 == 1) {
                val k = (p - 1) / 2
                if (first[k] < 0) first[k] = t
                lastF[k] = t
            }
        }
        return List(N) { intArrayOf(first[it], lastF[it] + 1) }
    }
}
