package com.stemkaraoke.app

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.nio.ByteOrder

/** PCM 16-bit xen kẽ các kênh. */
class Pcm(val sampleRate: Int, val channels: Int, val data: ShortArray) {
    val seconds: Double get() = data.size / channels.toDouble() / sampleRate
}

object AudioDec {
    fun decode(path: String): Pcm {
        val ex = MediaExtractor()
        ex.setDataSource(path)
        var track = -1
        var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")) {
                track = i
                fmt = f
                break
            }
        }
        if (track < 0 || fmt == null) throw Exception("File không có âm thanh")
        ex.selectTrack(track)
        var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var out = ShortArray(1 shl 20)
        var n = 0
        var inDone = false
        var outDone = false
        try {
            while (!outDone) {
                if (!inDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val sz = ex.readSampleData(buf, 0)
                        if (sz < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, sz, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi >= 0) {
                    val ob = codec.getOutputBuffer(oi)!!
                    ob.position(info.offset)
                    ob.limit(info.offset + info.size)
                    val sb = ob.order(ByteOrder.nativeOrder()).asShortBuffer()
                    val cnt = sb.remaining()
                    if (n + cnt > out.size) out = out.copyOf(maxOf(out.size * 2, n + cnt))
                    sb.get(out, n, cnt)
                    n += cnt
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = codec.outputFormat
                    sr = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }
        } finally {
            codec.stop()
            codec.release()
            ex.release()
        }
        return Pcm(sr, ch, out.copyOf(n))
    }

    /** Về mono 16 kHz, giá trị -1..1 (lấy trung bình theo khối để giảm méo tiếng). */
    fun to16kMono(p: Pcm): FloatArray {
        val frames = p.data.size / p.channels
        val ratio = p.sampleRate / 16000.0
        val outN = (frames / ratio).toInt()
        val out = FloatArray(outN)
        for (i in 0 until outN) {
            val a = (i * ratio).toInt()
            val b = minOf(frames, maxOf(a + 1, ((i + 1) * ratio).toInt()))
            var sum = 0f
            var c = 0
            for (f in a until b) {
                for (k in 0 until p.channels) sum += p.data[f * p.channels + k]
                c += p.channels
            }
            out[i] = if (c > 0) sum / c / 32768f else 0f
        }
        return out
    }
}
