package com.stemkaraoke.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Dựng video karaoke MP4 (H.264 + AAC) hoàn toàn trên máy, không cần ffmpeg. */
class Exporter(
    private val lines: List<KLine>,
    private val style: KStyle,
    private val instr: File,
    private val bgFile: File?,
    private val bgIsVideo: Boolean,
) {
    private val W = if (style.resolution == 1080) 1920 else 1280
    private val H = if (style.resolution == 1080) 1080 else 720
    private val fps = 30

    private val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bmp)
    private val px = IntArray(W * H)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private var bgStatic: Bitmap? = null
    private var retriever: MediaMetadataRetriever? = null
    private var vidDurUs = 1L
    private var bgFrame: Bitmap? = null

    init {
        val face = when (style.font) {
            "Noto Serif" -> "serif"
            "Noto Sans Mono" -> "monospace"
            else -> "sans-serif"
        }
        val tf = Typeface.create(face, if (style.bold) Typeface.BOLD else Typeface.NORMAL)
        fill.typeface = tf
        stroke.typeface = tf
    }

    // ------------------------------------------------------------ nền
    private fun cropScale(src: Bitmap): Bitmap {
        val s = maxOf(W / src.width.toFloat(), H / src.height.toFloat())
        val m = Matrix()
        m.postScale(s, s)
        m.postTranslate((W - src.width * s) / 2f, (H - src.height * s) / 2f)
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun prepareBackground() {
        val f = bgFile ?: return
        if (style.bgMode == "image") {
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(f.path, o)
            var sc = 1
            while (o.outWidth / sc > 2400) sc *= 2
            val src = android.graphics.BitmapFactory.decodeFile(
                f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sc })
                ?: throw Exception("Không đọc được ảnh nền")
            bgStatic = cropScale(src)
            src.recycle()
        } else if (style.bgMode == "video" && bgIsVideo) {
            val r = MediaMetadataRetriever()
            r.setDataSource(f.path)
            vidDurUs = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1000L) * 1000L
            if (vidDurUs <= 0) vidDurUs = 1_000_000L
            retriever = r
        }
    }

    private fun drawBackground(frame: Int, t: Double) {
        when (style.bgMode) {
            "green" -> canvas.drawColor(GREEN_KEY.toInt())
            "image" -> bgStatic?.let { canvas.drawBitmap(it, 0f, 0f, null) } ?: canvas.drawColor(0xFF000000.toInt())
            "video" -> {
                val r = retriever
                if (r != null && (bgFrame == null || frame % 2 == 0)) {
                    val us = (t * 1_000_000).toLong() % vidDurUs
                    val raw = r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
                    if (raw != null) {
                        bgFrame?.recycle()
                        bgFrame = cropScale(raw)
                        raw.recycle()
                    }
                }
                bgFrame?.let { canvas.drawBitmap(it, 0f, 0f, null) } ?: canvas.drawColor(0xFF000000.toInt())
            }
            else -> canvas.drawColor(style.bgColor.toInt())
        }
    }

    // ------------------------------------------------------------ chữ
    private fun sungX(line: KLine, t: Double): Float {
        var k = -1
        for (i in line.words.indices) if (t >= line.words[i].start) k = i
        if (k < 0) return 0f
        val w = line.words[k]
        val prefix = if (k == 0) 0f else fill.measureText(line.words.subList(0, k).joinToString(" ") + " ")
        val ww = fill.measureText(w.text)
        val frac = ((t - w.start) / maxOf(w.end - w.start, 0.01)).coerceIn(0.0, 1.0).toFloat()
        return prefix + ww * frac
    }

    private fun drawLyrics(t: Double) {
        val sc = H / 1080f
        val cy = style.posY * H
        val gap = style.size * 1.45f * sc
        for (slot in 0..1) {
            val idx = slotLine(lines, slot, t)
            if (idx < 0) continue
            val line = lines[idx]
            val text = line.text
            var size = style.size * sc
            fill.textSize = size
            var w = fill.measureText(text)
            val maxW = W - 160f * sc
            if (w > maxW) {
                size *= maxW / w
                fill.textSize = size
                w = fill.measureText(text)
            }
            stroke.textSize = size
            stroke.strokeWidth = style.outlineW * 2f * sc
            val x0 = (W - w) / 2f
            val y = cy + (if (slot == 0) -gap / 2 else gap / 2) - (fill.ascent() + fill.descent()) / 2
            if (style.outlineW > 0) {
                stroke.color = style.outline.toInt()
                canvas.drawText(text, x0, y, stroke)
            }
            fill.color = style.unsung.toInt()
            canvas.drawText(text, x0, y, fill)
            val sx = sungX(line, t)
            if (sx > 0f) {
                canvas.save()
                canvas.clipRect(x0, 0f, x0 + sx, H.toFloat())
                fill.color = style.sung.toInt()
                canvas.drawText(text, x0, y, fill)
                canvas.restore()
            }
        }
    }

    // ------------------------------------------------------------ RGB -> YUV
    private fun fillImage(img: Image) {
        bmp.getPixels(px, 0, W, 0, 0, W, H)
        val yP = img.planes[0]
        val uP = img.planes[1]
        val vP = img.planes[2]
        val yb = yP.buffer
        val ub = uP.buffer
        val vb = vP.buffer
        val yRow = yP.rowStride
        val uRow = uP.rowStride
        val vRow = vP.rowStride
        val uPix = uP.pixelStride
        val vPix = vP.pixelStride
        val yline = ByteArray(W)
        for (j in 0 until H) {
            val base = j * W
            for (i in 0 until W) {
                val c = px[base + i]
                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                yline[i] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte()
            }
            yb.position(j * yRow)
            yb.put(yline, 0, W)
            if (j % 2 == 0) {
                var i = 0
                while (i < W) {
                    val c = px[base + i]
                    val r = (c shr 16) and 255
                    val g = (c shr 8) and 255
                    val b = c and 255
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    ub.put((j / 2) * uRow + (i / 2) * uPix, u.toByte())
                    vb.put((j / 2) * vRow + (i / 2) * vPix, v.toByte())
                    i += 2
                }
            }
        }
    }

    // ------------------------------------------------------------ xuất
    private class Pending(val track: Int, val data: ByteArray, val pts: Long, val flags: Int)

    fun export(out: File, onProgress: (Float) -> Unit) {
        val ret = MediaMetadataRetriever()
        ret.setDataSource(instr.path)
        val durSec = (ret.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
        ret.release()
        if (durSec <= 0.0) throw Exception("Không đọc được độ dài nhạc")
        val totalFrames = (durSec * fps).toInt() + 1

        prepareBackground()
        val pcm: Pcm? = if (style.withAudio) AudioDec.decode(instr.path) else null

        val vfmt = MediaFormat.createVideoFormat("video/avc", W, H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, if (H >= 1080) 10_000_000 else 5_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        val venc = MediaCodec.createEncoderByType("video/avc")
        venc.configure(vfmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        venc.start()

        var aenc: MediaCodec? = null
        if (pcm != null) {
            val afmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, pcm.sampleRate, pcm.channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
            }
            aenc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            aenc.configure(afmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            aenc.start()
        }

        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var vTrack = -1
        var aTrack = -1
        var started = false
        var vDone = false
        var aDone = aenc == null
        val pending = ArrayList<Pending>()
        val info = MediaCodec.BufferInfo()

        fun write(track: Int, data: ByteArray, pts: Long, flags: Int) {
            val bi = MediaCodec.BufferInfo()
            bi.set(0, data.size, pts, flags)
            muxer.writeSampleData(track, ByteBuffer.wrap(data), bi)
        }

        fun tryStart() {
            if (!started && vTrack >= 0 && (aenc == null || aTrack >= 0)) {
                muxer.start()
                started = true
                for (p in pending) write(p.track, p.data, p.pts, p.flags)
                pending.clear()
            }
        }

        fun drain(codec: MediaCodec, video: Boolean) {
            while (true) {
                val oi = codec.dequeueOutputBuffer(info, 0)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val t = muxer.addTrack(codec.outputFormat)
                    if (video) vTrack = t else aTrack = t
                    tryStart()
                } else if (oi >= 0) {
                    val ob = codec.getOutputBuffer(oi)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0) {
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        val data = ByteArray(info.size)
                        ob.get(data)
                        val track = if (video) vTrack else aTrack
                        if (started) write(track, data, info.presentationTimeUs, info.flags)
                        else pending.add(Pending(track, data, info.presentationTimeUs, info.flags))
                    }
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(oi, false)
                    if (eos) {
                        if (video) vDone = true else aDone = true
                        return
                    }
                } else {
                    return
                }
            }
        }

        var vFrame = 0
        var vEosSent = false
        var aPos = 0
        var aEosSent = aenc == null
        try {
            while (!(vDone && aDone)) {
                var worked = false
                // ---- video
                if (!vEosSent) {
                    val idx = venc.dequeueInputBuffer(0)
                    if (idx >= 0) {
                        val pts = vFrame * 1_000_000L / fps
                        if (vFrame >= totalFrames) {
                            venc.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            vEosSent = true
                        } else {
                            val t = vFrame / fps.toDouble()
                            drawBackground(vFrame, t)
                            drawLyrics(t)
                            val img = venc.getInputImage(idx) ?: throw Exception("Thiết bị không hỗ trợ mã hóa video")
                            fillImage(img)
                            venc.queueInputBuffer(idx, 0, W * H * 3 / 2, pts, 0)
                            vFrame++
                            if (vFrame % 15 == 0) onProgress((vFrame.toFloat() / totalFrames).coerceAtMost(0.99f))
                        }
                        worked = true
                    }
                }
                // ---- âm thanh (đuổi theo video để ghép xen kẽ)
                if (aenc != null && pcm != null && !aEosSent) {
                    val vTime = vFrame / fps.toDouble()
                    while (true) {
                        val aTime = aPos / pcm.channels.toDouble() / pcm.sampleRate
                        if (aTime > vTime + 0.5 && !vEosSent) break
                        val ai = aenc.dequeueInputBuffer(0)
                        if (ai < 0) break
                        val buf = aenc.getInputBuffer(ai)!!
                        buf.clear()
                        var cnt = minOf(buf.capacity() / 2, pcm.data.size - aPos)
                        cnt -= cnt % pcm.channels
                        val pts = (aPos / pcm.channels) * 1_000_000L / pcm.sampleRate
                        if (cnt <= 0) {
                            aenc.queueInputBuffer(ai, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            aEosSent = true
                        } else {
                            buf.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm.data, aPos, cnt)
                            aenc.queueInputBuffer(ai, 0, cnt * 2, pts, 0)
                            aPos += cnt
                        }
                        worked = true
                        if (aEosSent) break
                    }
                }
                drain(venc, true)
                if (aenc != null) drain(aenc, false)
                if (!worked) Thread.sleep(2)
            }
            onProgress(1f)
        } finally {
            try { venc.stop() } catch (_: Exception) { }
            venc.release()
            try { aenc?.stop() } catch (_: Exception) { }
            aenc?.release()
            try { if (started) muxer.stop() } catch (_: Exception) { }
            muxer.release()
            retriever?.release()
            bmp.recycle()
        }
    }
}
