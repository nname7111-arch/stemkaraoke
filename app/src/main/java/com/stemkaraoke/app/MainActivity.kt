@file:OptIn(ExperimentalMaterial3Api::class)

package com.stemkaraoke.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.mutableStateOf
import java.io.File
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val crashFile = File(filesDir, "crash.txt")
        val last: String? = try {
            if (crashFile.exists()) crashFile.readText() else null
        } catch (_: Throwable) {
            null
        }
        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            try {
                crashFile.writeText(android.util.Log.getStackTraceString(e))
            } catch (_: Throwable) {
            }
            android.os.Process.killProcess(android.os.Process.myPid())
            System.exit(10)
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    var showCrash by remember { mutableStateOf(last != null) }
                    if (showCrash && last != null) {
                        CrashScreen(last) {
                            crashFile.delete()
                            showCrash = false
                        }
                    } else {
                        App()
                    }
                }
            }
        }
    }
}

@Composable
fun CrashScreen(text: String, onContinue: () -> Unit) {
    val clip = LocalClipboardManager.current
    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("App vừa bị lỗi ở lần chạy trước", style = MaterialTheme.typography.titleMedium)
        Text("Bấm \"Sao chép lỗi\" rồi gửi nội dung cho người hỗ trợ.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { clip.setText(AnnotatedString(text)) }) { Text("Sao chép lỗi") }
            OutlinedButton(onClick = onContinue) { Text("Thử mở app") }
        }
        SelectionContainer(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text(text.take(6000), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun App(vm: AppVm = viewModel()) {
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Nhập liệu", "Xem trước", "Kiểu chữ", "Xuất")
    Column(Modifier.fillMaxSize()) {
        Text(
            "StemKaraoke 1.0",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 8.dp),
        )
        TabRow(selectedTabIndex = tab) {
            tabs.forEachIndexed { i, t ->
                Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
            }
        }
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> InputTab(vm)
                1 -> PreviewTab(vm)
                2 -> StyleTab(vm)
                else -> ExportTab(vm)
            }
        }
        StatusBar(vm)
    }
}

@Composable
fun StatusBar(vm: AppVm) {
    if (vm.status.isEmpty() && !vm.busy) return
    Column(Modifier.fillMaxWidth().background(Color(0xFF1E1E24)).padding(12.dp)) {
        if (vm.busy) {
            val p = vm.progress
            if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
            Box(Modifier.size(6.dp))
        }
        Text(vm.status, style = MaterialTheme.typography.bodySmall)
    }
}

// ============================================================ TAB 1
@Composable
fun FileRow(label: String, name: String, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = onClick) { Text(label) }
        Text(name.ifEmpty { "chưa chọn" }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}

@Composable
fun InputTab(vm: AppVm) {
    val pickInstr = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) vm.pickInstr(u) }
    val pickVocal = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) vm.pickVocal(u) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("1. File nhạc", style = MaterialTheme.typography.titleSmall)
        FileRow("Chọn instrumental", vm.instrName) { pickInstr.launch(arrayOf("audio/*")) }
        FileRow("Chọn vocal", vm.vocalName) { pickVocal.launch(arrayOf("audio/*")) }

        Text("2. Lời bài hát", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = vm.lyrics,
            onValueChange = { vm.lyrics = it },
            label = { Text("Dán lời (mỗi câu một dòng)") },
            minLines = 8,
            modifier = Modifier.fillMaxWidth(),
        )

        Text("3. Mô hình AI (chạy offline trên máy)", style = MaterialTheme.typography.titleSmall)
        if (vm.models.isEmpty()) {
            Text("Chưa có danh sách mô hình.", style = MaterialTheme.typography.bodySmall)
        }
        vm.models.forEach { m ->
            val have = m.id in vm.installed
            Column(
                Modifier
                    .fillMaxWidth()
                    .border(if (vm.modelId == m.id) 2.dp else 1.dp, if (vm.modelId == m.id) Color.Cyan else Color.Gray, MaterialTheme.shapes.medium)
                    .clickable { vm.selectModel(m) }
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(m.name, style = MaterialTheme.typography.titleSmall)
                Text(m.note, style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (have) {
                        Text("Đã tải ✓ (${m.sizeMB}MB)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = { vm.deleteModel(m) }, enabled = !vm.busy) { Text("Xóa") }
                    } else {
                        Text("Chưa tải (${m.sizeMB}MB)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = { vm.downloadOnly(m) }, enabled = !vm.busy) { Text("Tải về") }
                    }
                }
            }
        }
        OutlinedButton(onClick = { vm.refreshModels() }, enabled = !vm.busy) { Text("Làm mới danh sách") }

        Button(onClick = { vm.align() }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
            Text("Khớp lời bằng AI")
        }
        Text(
            "Mô hình chưa tải sẽ tự tải khi bấm nút trên (cần mạng, chỉ một lần). " +
                "Vocal càng sạch (đã tách nhạc nền) thì khớp càng chính xác.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

// ============================================================ XEM TRƯỚC (dùng chung)
fun fam(f: String): FontFamily = when (f) {
    "Noto Serif" -> FontFamily.Serif
    "Noto Sans Mono" -> FontFamily.Monospace
    else -> FontFamily.SansSerif
}

@Composable
fun KaraokePreview(vm: AppVm) {
    val s = vm.style
    val demo = vm.lines.isEmpty()
    val ls = if (demo) DEMO else vm.lines
    val t = if (demo) 1.5 else vm.position
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .background(
                when (s.bgMode) {
                    "color" -> Color(s.bgColor)
                    "green" -> Color(GREEN_KEY)
                    else -> Color(0xFF202020)
                },
            ),
    ) {
        val bmp = vm.bgBitmap
        if ((s.bgMode == "image" || s.bgMode == "video") && bmp != null) {
            Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        val h = maxHeight
        val fs = (s.size / 1080f * h.value).sp
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.offset(y = h * (s.posY - 0.5f)),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                for (slot in 0..1) {
                    val idx = slotLine(ls, slot, t)
                    val text = if (idx < 0) " " else null
                    if (text != null) {
                        Text(text, fontSize = fs)
                    } else {
                        val line = ls[idx]
                        val a = buildAnnotatedString {
                            for (w in line.words) {
                                withStyle(SpanStyle(color = Color(if (t >= w.start) s.sung else s.unsung))) {
                                    append(w.text + " ")
                                }
                            }
                        }
                        Text(
                            a,
                            fontSize = fs,
                            fontFamily = fam(s.font),
                            fontWeight = if (s.bold) FontWeight.Bold else FontWeight.Normal,
                            textAlign = TextAlign.Center,
                            style = TextStyle(shadow = Shadow(Color(s.outline), Offset.Zero, s.outlineW * 2f)),
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

// ============================================================ TAB 2
@Composable
fun PreviewTab(vm: AppVm) {
    Column(Modifier.fillMaxSize()) {
        KaraokePreview(vm)
        Row(
            Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = { vm.togglePlay() }) { Text(if (vm.playing) "⏸" else "▶") }
            Slider(
                value = vm.position.toFloat(),
                onValueChange = { vm.seek(it.toDouble()) },
                valueRange = 0f..vm.duration.toFloat().coerceAtLeast(1f),
                modifier = Modifier.weight(1f),
            )
            Text(clock(vm.position) + "/" + clock(vm.duration), style = MaterialTheme.typography.bodySmall)
        }
        Row(
            Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Nghe vocal", style = MaterialTheme.typography.bodySmall)
            Slider(value = vm.vocalVol, onValueChange = { vm.setVocalVolume(it) }, modifier = Modifier.weight(1f))
        }
        Row(
            Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Dịch tất cả:", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { vm.shiftAll(-0.1) }) { Text("−0.1s") }
            OutlinedButton(onClick = { vm.shiftAll(0.1) }) { Text("+0.1s") }
        }
        if (vm.lines.isEmpty()) {
            Text(
                "Chưa có dữ liệu. Làm bước \"Khớp lời bằng AI\" ở tab Nhập liệu. (Đang hiện mẫu.)",
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(vm.lines) { i, l ->
                val sel = vm.selected == i
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(if (sel) Color(0x3300C7FF) else Color.Transparent)
                        .clickable {
                            vm.selected = i
                            vm.seek(l.start)
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text("${ts(l.start)}   ${l.text}")
                    if (sel) {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            OutlinedButton(onClick = { vm.shiftLine(i, -0.1) }) { Text("−0.1") }
                            OutlinedButton(onClick = { vm.shiftLine(i, 0.1) }) { Text("+0.1") }
                            Button(onClick = { vm.setLineStartNow(i) }) { Text("Gán = lúc này") }
                        }
                    }
                }
            }
        }
    }
}

// ============================================================ TAB 3
@Composable
fun ColorRow(label: String, current: Long, onPick: (Long) -> Unit) {
    Text(label, style = MaterialTheme.typography.bodySmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PALETTE.forEach { c ->
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Color(c))
                    .border(if (c == current) 3.dp else 1.dp, if (c == current) Color.Cyan else Color.Gray, CircleShape)
                    .clickable { onPick(c) },
            )
        }
    }
}

@Composable
fun StyleTab(vm: AppVm) {
    val s = vm.style
    val pickBg = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) vm.pickBg(u) }
    Column(Modifier.fillMaxSize()) {
        KaraokePreview(vm)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Font", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FONTS.forEach { f ->
                    FilterChip(selected = s.font == f, onClick = { vm.style = s.copy(font = f) }, label = { Text(f) })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = s.bold, onCheckedChange = { vm.style = s.copy(bold = it) })
                Text("In đậm")
            }
            Text("Cỡ chữ: ${s.size}")
            Slider(value = s.size.toFloat(), onValueChange = { vm.style = s.copy(size = it.toInt()) }, valueRange = 40f..160f)
            Text("Độ dày viền: ${s.outlineW}")
            Slider(value = s.outlineW.toFloat(), onValueChange = { vm.style = s.copy(outlineW = it.toInt()) }, valueRange = 0f..10f)
            Text("Vị trí dọc: ${(s.posY * 100).toInt()}%")
            Slider(value = s.posY, onValueChange = { vm.style = s.copy(posY = it) }, valueRange = 0.2f..0.92f)

            ColorRow("Màu chữ đã hát", s.sung) { vm.style = s.copy(sung = it) }
            ColorRow("Màu chữ chưa hát", s.unsung) { vm.style = s.copy(unsung = it) }
            ColorRow("Màu viền", s.outline) { vm.style = s.copy(outline = it) }

            Text("Nền", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = s.bgMode == "green", onClick = { vm.style = s.copy(bgMode = "green") }, label = { Text("Xanh lá (tách nền)") })
                FilterChip(selected = s.bgMode == "color", onClick = { vm.style = s.copy(bgMode = "color") }, label = { Text("Màu") })
                FilterChip(
                    selected = s.bgMode == "image" || s.bgMode == "video",
                    onClick = { if (vm.hasBg) vm.useBg() else pickBg.launch(arrayOf("image/*", "video/*")) },
                    label = { Text("Ảnh / Video") },
                )
            }
            when (s.bgMode) {
                "color" -> ColorRow("Màu nền", s.bgColor) { vm.style = s.copy(bgColor = it) }
                "green" -> Text(
                    "Xuất video nền xanh lá. Trong CapCut, KineMaster, Premiere... dùng \"Chroma key / Xóa nền\" " +
                        "chọn màu xanh lá để có chữ nền trong suốt.",
                    style = MaterialTheme.typography.bodySmall,
                )
                else -> {
                    FileRow("Chọn ảnh/video", vm.bgName) { pickBg.launch(arrayOf("image/*", "video/*")) }
                    if (vm.bgIsVideo) Text("Video nền chỉ hiện khi xuất (bản xem trước dùng 1 khung hình).", style = MaterialTheme.typography.bodySmall)
                }
            }

            Text("Độ phân giải", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = s.resolution == 720, onClick = { vm.style = s.copy(resolution = 720) }, label = { Text("720p (nhanh)") })
                FilterChip(selected = s.resolution == 1080, onClick = { vm.style = s.copy(resolution = 1080) }, label = { Text("1080p (chậm hơn)") })
            }
        }
    }
}

// ============================================================ TAB 4
@Composable
fun ExportTab(vm: AppVm) {
    val s = vm.style
    val bgNote = when (s.bgMode) {
        "green" -> "nền xanh lá (tách nền bằng chroma key)"
        "image" -> "nền ảnh"
        "video" -> "nền video (dựng chậm hơn)"
        else -> "nền màu"
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Xuất video", style = MaterialTheme.typography.titleMedium)
        Text("MP4 H.264 · ${s.resolution}p · $bgNote")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = s.withAudio, onCheckedChange = { vm.style = s.copy(withAudio = it) })
            Text("Kèm nhạc nền (instrumental)")
        }
        Button(onClick = { vm.render() }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
            Text("Xuất video karaoke")
        }
        Text(
            "Video được dựng ngay trên máy và lưu trong Movies/StemKaraoke. " +
                "Bài 4 phút có thể mất vài phút; giữ màn hình sáng và không thoát app.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text("Xuất file lời", style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = { vm.saveLrc() }, modifier = Modifier.fillMaxWidth()) {
            Text("Lưu file .LRC (Download/StemKaraoke)")
        }
    }
}
