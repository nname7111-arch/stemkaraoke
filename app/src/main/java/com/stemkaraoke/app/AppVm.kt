package com.stemkaraoke.app

import android.app.Application
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

class AppVm(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("stemkaraoke", 0)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Mọi thay đổi trạng thái giao diện phải chạy trên luồng chính. */
    private fun ui(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    // ---- dữ liệu
    var models by mutableStateOf<List<ModelInfo>>(emptyList())
    var modelId by mutableStateOf(prefs.getString("model", "") ?: "")
    var installed by mutableStateOf<Set<String>>(emptySet())
    var instrName by mutableStateOf("")
    var vocalName by mutableStateOf("")
    var bgName by mutableStateOf("")
    var lyrics by mutableStateOf("")
    var lines by mutableStateOf<List<KLine>>(emptyList())
    var style by mutableStateOf(KStyle())
    var bgBitmap by mutableStateOf<Bitmap?>(null)
    var bgIsVideo by mutableStateOf(false)

    // ---- trạng thái
    var status by mutableStateOf("")
    var progress by mutableStateOf<Float?>(null)
    var busy by mutableStateOf(false)
    var selected by mutableIntStateOf(-1)

    // ---- phát nhạc
    var playing by mutableStateOf(false)
    var position by mutableDoubleStateOf(0.0)
    var duration by mutableDoubleStateOf(1.0)
    var vocalVol by mutableFloatStateOf(0.6f)
    var instrVol by mutableFloatStateOf(1f)

    // ---- chỉnh chữ trên timeline
    var viewStart by mutableDoubleStateOf(0.0)
    var selWord by mutableIntStateOf(-1)
    var peaks by mutableStateOf<FloatArray?>(null)
    var canUndo by mutableStateOf(false)
    private val undoStack = ArrayList<List<KLine>>()

    private var instrFile: File? = null
    private var vocalFile: File? = null
    private var bgFile: File? = null
    private var pInstr: MediaPlayer? = null
    private var pVocal: MediaPlayer? = null
    private val master: MediaPlayer? get() = pInstr ?: pVocal

    init {
        try {
            refreshModels()
        } catch (e: Throwable) {
            status = "Lỗi khởi động: ${e.message}"
        }
        viewModelScope.launch {
            while (true) {
                if (playing) {
                    try {
                        master?.let { position = it.currentPosition / 1000.0 }
                    } catch (_: Throwable) {
                    }
                }
                delay(40)
            }
        }
    }

    override fun onCleared() {
        pInstr?.release()
        pVocal?.release()
    }

    // ------------------------------------------------------------ chọn file
    private fun copyToCache(uri: Uri, prefix: String): Pair<File, String> {
        val cr = app.contentResolver
        var name = prefix
        cr.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) name = c.getString(i)
            }
        }
        val ext = name.substringAfterLast('.', "bin")
        val f = File(app.cacheDir, "$prefix.$ext")
        cr.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        return f to name
    }

    private fun makePlayer(f: File): MediaPlayer =
        MediaPlayer().apply {
            setDataSource(f.path)
            prepare()
        }

    private fun attachEnd(p: MediaPlayer) {
        p.setOnCompletionListener {
            playing = false
            try {
                pInstr?.pause()
                pVocal?.pause()
            } catch (_: Throwable) {
            }
        }
    }

    private fun applyVolumes() {
        val vv = if (pInstr == null) 1f else vocalVol
        try {
            pVocal?.setVolume(vv, vv)
            pInstr?.setVolume(instrVol, instrVol)
        } catch (_: Throwable) {
        }
    }

    fun pickInstr(uri: Uri) {
        viewModelScope.launch {
            try {
                val (f, name) = withContext(Dispatchers.IO) { copyToCache(uri, "instr") }
                stopAll()
                pInstr?.release()
                val p = makePlayer(f)
                pVocal?.setOnCompletionListener(null)
                attachEnd(p)
                pInstr = p
                instrFile = f
                instrName = name
                duration = maxOf(1.0, p.duration / 1000.0)
                position = 0.0
                applyVolumes()
                status = "Đã chọn instrumental"
            } catch (e: Exception) {
                status = "Không đọc được file nhạc: ${e.message}"
            }
        }
    }

    fun pickVocal(uri: Uri) {
        viewModelScope.launch {
            try {
                val (f, name) = withContext(Dispatchers.IO) { copyToCache(uri, "vocal") }
                stopAll()
                pVocal?.release()
                val p = makePlayer(f)
                pVocal = p
                vocalFile = f
                vocalName = name
                if (pInstr == null) {
                    attachEnd(p)
                    duration = maxOf(1.0, p.duration / 1000.0)
                    position = 0.0
                }
                applyVolumes()
                status = if (pInstr == null) "Đã chọn vocal (chưa có instrumental, sẽ nghe bằng vocal)" else "Đã chọn vocal"
                peaks = null
                peaks = withContext(Dispatchers.IO) {
                    try {
                        computePeaks(f.path)
                    } catch (_: Throwable) {
                        null
                    }
                }
            } catch (e: Exception) {
                status = "Không đọc được file vocal: ${e.message}"
            }
        }
    }

    /** Đường sóng âm của vocal: 100 điểm mỗi giây, đã chuẩn hóa 0..1. */
    private fun computePeaks(path: String): FloatArray {
        val mono = AudioDec.to16kMono(AudioDec.decode(path))
        val n = mono.size / 160
        val out = FloatArray(n)
        var mx = 1e-6f
        for (i in 0 until n) {
            var m = 0f
            for (k in 0 until 160) {
                val a = Math.abs(mono[i * 160 + k])
                if (a > m) m = a
            }
            out[i] = m
            if (m > mx) mx = m
        }
        for (i in out.indices) out[i] = Math.sqrt((out[i] / mx).toDouble()).toFloat()
        return out
    }

    fun pickBg(uri: Uri) {
        viewModelScope.launch {
            try {
                val isVideo = app.contentResolver.getType(uri)?.startsWith("video") == true
                val (f, name) = withContext(Dispatchers.IO) { copyToCache(uri, "bg") }
                val bmp = withContext(Dispatchers.IO) { if (isVideo) videoFrame(f) else decodeImage(f) }
                bgFile = f
                bgName = name
                bgIsVideo = isVideo
                bgBitmap = bmp
                style = style.copy(bgMode = if (isVideo) "video" else "image")
            } catch (e: Exception) {
                status = "Không đọc được file nền: ${e.message}"
            }
        }
    }

    val hasBg: Boolean get() = bgFile != null

    fun useBg() {
        if (bgFile != null) style = style.copy(bgMode = if (bgIsVideo) "video" else "image")
    }

    private fun decodeImage(f: File): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (o.outWidth / s > 1600) s *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    }

    private fun videoFrame(f: File): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.path)
            r.getFrameAtTime(1_000_000)
        } finally {
            r.release()
        }
    }

    // ------------------------------------------------------------ phát nhạc
    private fun stopAll() {
        try {
            pInstr?.pause()
            pVocal?.pause()
        } catch (_: Exception) {
        }
        playing = false
    }

    fun togglePlay() {
        val a = master
        if (a == null) {
            status = "Chưa chọn file nhạc để phát. Hãy chọn instrumental hoặc vocal ở tab Nhập liệu."
            return
        }
        try {
            if (playing) {
                stopAll()
            } else {
                if (a.currentPosition >= a.duration - 100) seek(0.0)
                pInstr?.start()
                pVocal?.start()
                playing = true
            }
        } catch (e: Throwable) {
            playing = false
            status = "Không phát được: ${e.message}"
        }
    }

    fun seek(sec: Double) {
        val ms = (sec * 1000).toInt().coerceIn(0, (duration * 1000).toInt())
        try {
            pInstr?.seekTo(ms)
            pVocal?.seekTo(ms)
        } catch (_: Throwable) {
        }
        position = ms / 1000.0
    }

    fun playFrom(sec: Double) {
        seek(maxOf(0.0, sec))
        if (!playing) togglePlay()
    }

    fun setVocalVolume(v: Float) {
        vocalVol = v
        applyVolumes()
    }

    fun setInstrVolume(v: Float) {
        instrVol = v
        applyVolumes()
    }

    // ------------------------------------------------------------ chỉnh thời gian
    fun pushUndo() {
        undoStack.add(lines)
        if (undoStack.size > 40) undoStack.removeAt(0)
        canUndo = true
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        lines = undoStack.removeAt(undoStack.size - 1)
        canUndo = undoStack.isNotEmpty()
        if (selected !in lines.indices) {
            selected = -1
            selWord = -1
        }
    }

    fun shiftLine(i: Int, d: Double) {
        if (i !in lines.indices) return
        pushUndo()
        lines = lines.toMutableList().also { it[i] = it[i].shift(d) }
    }

    fun shiftAll(d: Double) {
        pushUndo()
        lines = lines.map { it.shift(d) }
    }

    fun setLineStartNow(i: Int) {
        if (i in lines.indices) shiftLine(i, position - lines[i].start)
    }

    private fun setWord(l: Int, w: Int, s: Double, e: Double) {
        val ln = lines[l]
        val nw = ln.words.toMutableList()
        nw[w] = KWord(ln.words[w].text, s, e)
        lines = lines.toMutableList().also { it[l] = KLine(nw) }
    }

    private fun prevOf(l: Int, w: Int): Pair<Int, Int>? =
        if (w > 0) l to w - 1 else if (l > 0) (l - 1) to lines[l - 1].words.lastIndex else null

    private fun nextOf(l: Int, w: Int): Pair<Int, Int>? =
        if (w < lines[l].words.lastIndex) l to w + 1 else if (l < lines.lastIndex) (l + 1) to 0 else null

    /** mode: 0 = dời cả chữ, 1 = kéo mép trái, 2 = kéo mép phải. Mép đang dính chữ bên cạnh thì kéo theo. */
    fun dragWord(l: Int, w: Int, mode: Int, dt: Double) {
        if (l !in lines.indices || w !in lines[l].words.indices) return
        val cur = lines[l].words[w]
        val minLen = 0.03
        when (mode) {
            0 -> {
                val len = cur.end - cur.start
                val s = maxOf(0.0, cur.start + dt)
                setWord(l, w, s, s + len)
            }
            1 -> {
                val p = prevOf(l, w)
                val pw = p?.let { lines[it.first].words[it.second] }
                val touch = pw != null && Math.abs(pw.end - cur.start) < 0.06
                var ns = cur.start + dt
                if (touch) ns = maxOf(ns, pw!!.start + minLen)
                ns = minOf(maxOf(0.0, ns), cur.end - minLen)
                setWord(l, w, ns, cur.end)
                if (touch) setWord(p!!.first, p.second, pw!!.start, ns)
            }
            else -> {
                val n = nextOf(l, w)
                val nw = n?.let { lines[it.first].words[it.second] }
                val touch = nw != null && Math.abs(nw.start - cur.end) < 0.06
                var ne = cur.end + dt
                if (touch) ne = minOf(ne, nw!!.end - minLen)
                ne = maxOf(ne, cur.start + minLen)
                setWord(l, w, cur.start, ne)
                if (touch) setWord(n!!.first, n.second, ne, nw!!.end)
            }
        }
    }

    /** Nhích đầu/cuối chữ theo giây (dùng cho nút ±10ms). */
    fun nudgeWord(l: Int, w: Int, ds: Double, de: Double) {
        if (l !in lines.indices || w !in lines[l].words.indices) return
        pushUndo()
        val cur = lines[l].words[w]
        val s = maxOf(0.0, cur.start + ds)
        val e = maxOf(s + 0.03, cur.end + de)
        setWord(l, w, s, e)
    }

    fun selectWordStep(dir: Int) {
        if (lines.isEmpty()) return
        var l = if (selected in lines.indices) selected else 0
        var w = if (selWord >= 0) selWord else -1
        if (dir > 0) {
            if (w + 1 <= lines[l].words.lastIndex) w++
            else if (l < lines.lastIndex) { l++; w = 0 }
        } else {
            if (w - 1 >= 0) w--
            else if (l > 0) { l--; w = lines[l].words.lastIndex }
            else w = 0
        }
        selected = l
        selWord = maxOf(0, w)
        val wd = lines[l].words[selWord]
        if (wd.start < viewStart || wd.start > viewStart + 6) viewStart = maxOf(0.0, wd.start - 1.0)
    }

    /** Thay toàn bộ lời bằng lời mới có đúng số dòng. Trả về thông báo lỗi, hoặc null nếu thành công. */
    fun replaceLyrics(text: String): String? {
        val newLines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return "Chưa có lời đã khớp để thay."
        if (newLines.size != lines.size) {
            return "Số dòng không khớp: lời mới có ${newLines.size} dòng, lời hiện tại có ${lines.size} dòng."
        }
        pushUndo()
        lines = lines.mapIndexed { i, old ->
            val ws = newLines[i].split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (ws.size == old.words.size) {
                KLine(old.words.mapIndexed { k, w -> KWord(ws[k], w.start, w.end) })
            } else {
                redistribute(ws, old.start, maxOf(old.end, old.start + 0.3 * ws.size))
            }
        }
        lyrics = newLines.joinToString("\n")
        selected = -1
        selWord = -1
        return null
    }

    private fun redistribute(ws: List<String>, s: Double, e: Double): KLine {
        val weights = ws.map { maxOf(1, it.length).toDouble() }
        val total = weights.sum()
        var t = s
        val out = ArrayList<KWord>()
        for ((i, w) in ws.withIndex()) {
            val len = (e - s) * weights[i] / total
            out.add(KWord(w, t, t + len))
            t += len
        }
        return KLine(out)
    }

    // ------------------------------------------------------------ mô hình AI
    private val modelsDir get() = File(app.filesDir, "models").also { it.mkdirs() }
    private fun releaseUrl(file: String) = "https://github.com/${BuildConfig.REPO_SLUG}/releases/download/models/$file"

    private fun parseModels(txt: String): List<ModelInfo> {
        val arr = JSONArray(txt)
        return List(arr.length()) {
            val o = arr.getJSONObject(it)
            ModelInfo(o.getString("id"), o.getString("name"), o.optString("note"),
                o.getString("onnx"), o.getString("vocab"), o.optInt("sizeMB"))
        }
    }

    private fun isInstalled(m: ModelInfo) =
        File(modelsDir, m.onnx).exists() && File(modelsDir, m.vocab).exists()

    private fun updateInstalled() {
        installed = models.filter { isInstalled(it) }.map { it.id }.toSet()
        if (models.isNotEmpty() && models.none { it.id == modelId }) modelId = models.first().id
    }

    fun refreshModels() {
        viewModelScope.launch {
            try {
                val cache = File(app.filesDir, "models.json")
                try {
                    if (BuildConfig.REPO_SLUG.isEmpty()) throw Exception("APK build thiếu tên repo")
                    status = "Đang lấy danh sách mô hình AI..."
                    val txt = withContext(Dispatchers.IO) { Api.text(releaseUrl("models.json")) }
                    models = parseModels(txt)
                    withContext(Dispatchers.IO) { cache.writeText(txt) }
                    status = "Có ${models.size} mô hình AI"
                } catch (e: Exception) {
                    val saved = withContext(Dispatchers.IO) { if (cache.exists()) cache.readText() else null }
                    if (saved != null) {
                        models = parseModels(saved)
                        status = "Không lấy được danh sách mới, dùng danh sách đã lưu"
                    } else {
                        status = "Chưa lấy được danh sách mô hình: ${e.message}. " +
                            "Hãy chắc chắn repo là Public, Actions đã chạy xong và máy có mạng."
                    }
                }
                updateInstalled()
            } catch (e: Throwable) {
                status = "Lỗi: ${e.message}"
            }
        }
    }

    fun deleteModel(m: ModelInfo) {
        File(modelsDir, m.onnx).delete()
        File(modelsDir, m.vocab).delete()
        updateInstalled()
    }

    /** Chạy trên luồng nền; cập nhật giao diện qua ui{}. */
    private fun downloadModel(m: ModelInfo) {
        for ((i, name) in listOf(m.vocab, m.onnx).withIndex()) {
            val dest = File(modelsDir, name)
            if (dest.exists()) continue
            val part = File(modelsDir, "$name.part")
            ui { status = "Đang tải ${m.name} (${m.sizeMB}MB)..." }
            var lastPct = -1
            Api.download(releaseUrl(name), part) { p ->
                val pct = (p * 100).toInt()
                if (pct != lastPct) {
                    lastPct = pct
                    ui { progress = if (i == 0) p * 0.02f else p }
                }
            }
            part.renameTo(dest)
        }
    }

    fun downloadOnly(m: ModelInfo) {
        if (busy) return
        selectModel(m)
        viewModelScope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { downloadModel(m) }
                status = "Đã tải xong: ${m.name}"
            } catch (e: Throwable) {
                status = "Lỗi tải mô hình: ${e.message}"
            }
            busy = false
            progress = null
            updateInstalled()
        }
    }

    fun selectModel(m: ModelInfo) {
        modelId = m.id
        prefs.edit().putString("model", m.id).apply()
    }

    // ------------------------------------------------------------ AI + xuất
    fun align() {
        val v = vocalFile
        if (v == null || lyrics.isBlank()) {
            status = "Cần chọn file vocal và dán lời bài hát"
            return
        }
        val m = models.firstOrNull { it.id == modelId }
        if (m == null) {
            status = "Chưa có mô hình AI. Bấm \"Làm mới danh sách\" (cần mạng)."
            return
        }
        prefs.edit().putString("model", m.id).apply()
        val lyr = lyrics
        viewModelScope.launch {
            busy = true
            progress = null
            try {
                if (!isInstalled(m)) {
                    withContext(Dispatchers.IO) { downloadModel(m) }
                    updateInstalled()
                }
                progress = 0f
                val onnx = File(modelsDir, m.onnx)
                val vocab = File(modelsDir, m.vocab)
                val out = withContext(Dispatchers.Default) {
                    Aligner.align(onnx, vocab, v.path, lyr) { p, msg ->
                        ui {
                            progress = p
                            status = msg
                        }
                    }
                }
                lines = out
                selected = -1
                status = "Xong! ${out.size} dòng. Sang tab Xem trước để kiểm tra."
            } catch (e: Throwable) {
                status = "Lỗi: ${e.message}"
            }
            busy = false
            progress = null
        }
    }

    fun render() {
        val ins = instrFile
        if (ins == null || lines.isEmpty()) {
            status = "Cần có nhạc instrumental và đã khớp lời"
            return
        }
        val s = style
        val needBg = s.bgMode == "image" || s.bgMode == "video"
        if (needBg && bgFile == null) {
            status = "Chưa chọn ảnh/video nền"
            return
        }
        stopAll()
        val ls = lines
        val bg = if (needBg) bgFile else null
        val isVid = bgIsVideo
        val name = baseName() + "_karaoke.mp4"
        viewModelScope.launch {
            busy = true
            progress = 0f
            status = "Đang dựng video trên máy... (giữ màn hình sáng, đừng thoát app)"
            try {
                val out = File(app.cacheDir, "out.mp4")
                withContext(Dispatchers.Default) {
                    Exporter(ls, s, ins, bg, isVid).export(out) { p -> ui { progress = p } }
                }
                status = "Đang lưu video..."
                withContext(Dispatchers.IO) {
                    saveMedia(out, name, "video/mp4", MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/StemKaraoke")
                }
                status = "Đã lưu video: Movies/StemKaraoke/$name"
            } catch (e: Throwable) {
                status = "Lỗi: ${e.message}"
            }
            busy = false
            progress = null
        }
    }

    fun saveLrc() {
        if (lines.isEmpty()) {
            status = "Chưa có lời đã khớp"
            return
        }
        val txt = toLrc(lines)
        val name = baseName() + ".lrc"
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val f = File(app.cacheDir, "lyrics.lrc")
                    f.writeText(txt)
                    saveMedia(f, name, "application/octet-stream", MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/StemKaraoke")
                }
                status = "Đã lưu: Download/StemKaraoke/$name"
            } catch (e: Throwable) {
                status = "Lỗi: ${e.message}"
            }
        }
    }

    private fun baseName(): String =
        instrName.substringBeforeLast('.').ifBlank { "StemKaraoke" }.replace(Regex("[^\\p{L}\\p{N}_-]+"), "_")

    private fun saveMedia(file: File, name: String, mime: String, collection: Uri, relPath: String) {
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
        }
        val uri = app.contentResolver.insert(collection, cv) ?: throw Exception("Không tạo được file")
        app.contentResolver.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
    }
}
