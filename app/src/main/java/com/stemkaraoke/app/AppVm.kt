package com.stemkaraoke.app

import android.app.Application
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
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

    private var instrFile: File? = null
    private var vocalFile: File? = null
    private var bgFile: File? = null
    private var pInstr: MediaPlayer? = null
    private var pVocal: MediaPlayer? = null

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
                        pInstr?.let { position = it.currentPosition / 1000.0 }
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

    fun pickInstr(uri: Uri) {
        viewModelScope.launch {
            try {
                val (f, name) = withContext(Dispatchers.IO) { copyToCache(uri, "instr") }
                stopAll()
                pInstr?.release()
                val p = makePlayer(f)
                p.setOnCompletionListener {
                    playing = false
                    pVocal?.pause()
                }
                pInstr = p
                instrFile = f
                instrName = name
                duration = maxOf(1.0, p.duration / 1000.0)
                position = 0.0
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
                p.setVolume(vocalVol, vocalVol)
                pVocal = p
                vocalFile = f
                vocalName = name
                status = "Đã chọn vocal"
            } catch (e: Exception) {
                status = "Không đọc được file vocal: ${e.message}"
            }
        }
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
        val a = pInstr ?: return
        if (playing) {
            stopAll()
        } else {
            if (a.currentPosition >= a.duration - 100) seek(0.0)
            a.start()
            pVocal?.start()
            playing = true
        }
    }

    fun seek(sec: Double) {
        val ms = (sec * 1000).toInt().coerceIn(0, (duration * 1000).toInt())
        pInstr?.seekTo(ms)
        pVocal?.seekTo(ms)
        position = sec
    }

    fun setVocalVolume(v: Float) {
        vocalVol = v
        pVocal?.setVolume(v, v)
    }

    // ------------------------------------------------------------ chỉnh thời gian
    fun shiftLine(i: Int, d: Double) {
        if (i !in lines.indices) return
        lines = lines.toMutableList().also { it[i] = it[i].shift(d) }
    }

    fun shiftAll(d: Double) {
        lines = lines.map { it.shift(d) }
    }

    fun setLineStartNow(i: Int) {
        if (i in lines.indices) shiftLine(i, position - lines[i].start)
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
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cache = File(app.filesDir, "models.json")
                try {
                    if (BuildConfig.REPO_SLUG.isEmpty()) throw Exception("APK build thiếu tên repo")
                    status = "Đang lấy danh sách mô hình AI..."
                    val txt = Api.text(releaseUrl("models.json"))
                    models = parseModels(txt)
                    cache.writeText(txt)
                    status = "Có ${models.size} mô hình AI"
                } catch (e: Exception) {
                    if (cache.exists()) {
                        models = parseModels(cache.readText())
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

    private fun downloadModel(m: ModelInfo) {
        for ((i, name) in listOf(m.vocab, m.onnx).withIndex()) {
            val dest = File(modelsDir, name)
            if (dest.exists()) continue
            val part = File(modelsDir, "$name.part")
            status = "Đang tải ${m.name} (${m.sizeMB}MB)..."
            Api.download(releaseUrl(name), part) { p -> progress = if (i == 0) p * 0.02f else p }
            part.renameTo(dest)
        }
    }

    fun downloadOnly(m: ModelInfo) {
        if (busy) return
        modelId = m.id
        viewModelScope.launch(Dispatchers.IO) {
            busy = true
            try {
                downloadModel(m)
                status = "Đã tải xong: ${m.name}"
            } catch (e: Exception) {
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
        viewModelScope.launch(Dispatchers.Default) {
            busy = true
            progress = null
            try {
                if (!isInstalled(m)) {
                    withContext(Dispatchers.IO) { downloadModel(m) }
                    updateInstalled()
                }
                progress = 0f
                val out = Aligner.align(File(modelsDir, m.onnx), File(modelsDir, m.vocab), v.path, lyrics) { p, msg ->
                    progress = p
                    status = msg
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
        viewModelScope.launch(Dispatchers.Default) {
            busy = true
            progress = 0f
            status = "Đang dựng video trên máy... (giữ màn hình sáng, đừng thoát app)"
            try {
                val out = File(app.cacheDir, "out.mp4")
                Exporter(lines, s, ins, if (needBg) bgFile else null, bgIsVideo).export(out) { p -> progress = p }
                val name = baseName() + "_karaoke.mp4"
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
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val f = File(app.cacheDir, "lyrics.lrc")
                f.writeText(toLrc(lines))
                val name = baseName() + ".lrc"
                saveMedia(f, name, "application/octet-stream", MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/StemKaraoke")
                status = "Đã lưu: Download/StemKaraoke/$name"
            } catch (e: Exception) {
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
