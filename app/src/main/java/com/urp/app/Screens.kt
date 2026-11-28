package com.urp.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.urp.core.IntegrityStatus
import com.urp.core.MediaItem
import com.urp.core.MediaKind
import com.urp.core.Origin
import com.urp.core.Source
import com.urp.scanner.PartitionKind
import com.urp.scanner.ScanEngine
import com.urp.scanner.ScanEngines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val GROUPS = listOf("سليمة", "تالفة جزئياً", "تحتاج إلى إصلاح", "لم يتم التحقق")

private fun groupOf(i: MediaItem) = when (i.report.status) {
    IntegrityStatus.INTACT -> 0
    IntegrityStatus.PARTIAL -> 1
    IntegrityStatus.NEEDS_REPAIR -> 2
    IntegrityStatus.UNVERIFIED -> 3
}

private fun originLabel(o: Origin) = when (o) {
    Origin.MEDIASTORE_TRASH -> "سلة المحذوفات"
    Origin.TRASH_FOLDER -> "مجلد محذوفات"
    Origin.THUMBNAIL_CACHE -> "مصغرة مخبأة"
    Origin.DAMAGED_EXISTING -> "ملف تالف موجود"
    Origin.RAW_CARVE -> "بيانات خام (Root)"
    Origin.CACHE_FILE -> "ملف مخبأ (Cache)"
    Origin.FS_DELETED -> "محذوف من نظام الملفات"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UrpApp(vm: MainViewModel, dark: Boolean) {
    val ctx = LocalContext.current
    val snack = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<ScanEngine?>(null) }
    var askAllFiles by remember { mutableStateOf<ScanEngine?>(null) }
    var launchedSettings by remember { mutableStateOf(false) }
    var showRootConfirm by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<MediaItem?>(null) }

    val mediaPerms = if (Build.VERSION.SDK_INT >= 33)
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    fun hasMedia() = mediaPerms.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

    fun afterMedia(e: ScanEngine) {
        if (e.needsAllFiles && Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            launchedSettings = false; askAllFiles = e
        } else vm.startScan(e)
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val e = pending; pending = null
        if (e != null) {
            if (hasMedia()) afterMedia(e) else vm.message = "لا يمكن الفحص دون صلاحية قراءة الوسائط"
        }
    }
    val allFilesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val e = askAllFiles; askAllFiles = null; launchedSettings = false
        if (e != null) vm.startScan(e)
    }
    val outPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            ctx.contentResolver.takePersistableUriPermission(
                u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            vm.chooseOutTree(u)
        }
    }
    val sdPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            vm.chooseSdTree(u)
            vm.message = "تم اختيار مجلد البطاقة. اضغط فحص بطاقة SD"
        }
    }

    fun request(e: ScanEngine) {
        if (hasMedia()) afterMedia(e) else { pending = e; permLauncher.launch(mediaPerms) }
    }

    LaunchedEffect(vm.message) {
        vm.message?.let { snack.showSnackbar(it); vm.message = null }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            Column {
                if (vm.selected.isNotEmpty() || vm.recovering) RecoverBar(vm) { outPicker.launch(null) }
                NavigationBar {
                    val tabs = listOf("الرئيسية" to Icons.Default.Home, "الصور" to Icons.Default.Image,
                        "الفيديو" to Icons.Default.Videocam, "المستعادة" to Icons.Default.Restore)
                    tabs.forEachIndexed { i, (label, icon) ->
                        NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Icon(icon, label) }, label = { Text(label) })
                    }
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> HomeScreen(vm, dark, onQuick = { request(ScanEngines.quick) }, onDeep = { request(ScanEngines.deep) },
                    onRoot = { showRootConfirm = true }, onEngine = { request(it) }, onPickSd = { sdPicker.launch(null) })
                1 -> ResultsScreen(vm, MediaKind.PHOTO) { preview = it }
                2 -> ResultsScreen(vm, MediaKind.VIDEO) { preview = it }
                else -> RecoveredScreen(vm)
            }
        }
    }

    preview?.let { PreviewDialog(vm, it) { preview = null } }

    val ae = askAllFiles
    if (ae != null && !launchedSettings) {
        AlertDialog(
            onDismissRequest = { askAllFiles = null },
            title = { Text("الوصول إلى كل الملفات (اختياري)") },
            text = { Text("لفحص مجلدات المحذوفات والمصغرات ومجلدات التطبيقات الأخرى يحتاج التطبيق إلى صلاحية «الوصول إلى كل الملفات». يُستخدم للقراءة فقط ولا يُعدّل ولا يحذف أي ملف أصلي. يمكنك المتابعة دونها بنتائج أقل.") },
            confirmButton = {
                TextButton(onClick = {
                    launchedSettings = true
                    allFilesLauncher.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
                }) { Text("فتح الإعدادات") }
            },
            dismissButton = { TextButton(onClick = { askAllFiles = null; vm.startScan(ae) }) { Text("متابعة بدونها") } },
        )
    }

    if (showRootConfirm) {
        AlertDialog(
            onDismissRequest = { showRootConfirm = false },
            icon = { Icon(Icons.Default.Security, null) },
            title = { Text("الفحص مع Root") },
            text = { Text("سيطلب التطبيق صلاحية Root من مدير Root لديك (Magisk/KernelSU). سيقرأ القسم للقراءة فقط عبر أمر dd ولن يكتب على أي قطاع. الأجهزة المشفّرة (معظم الهواتف الحديثة) لن تُنتج نتائج من قسم الذاكرة الداخلية. هل توافق؟") },
            confirmButton = { TextButton(onClick = { showRootConfirm = false; vm.prepareRoot() }) { Text("أوافق") } },
            dismissButton = { TextButton(onClick = { showRootConfirm = false }) { Text("إلغاء") } },
        )
    }
    when (val rs = vm.rootState) {
        is RootState.Checking -> AlertDialog(
            onDismissRequest = {}, confirmButton = {},
            title = { Text("جارٍ التحقق من Root...") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
        )
        is RootState.NoRoot -> AlertDialog(
            onDismissRequest = { vm.rootState = RootState.Idle },
            title = { Text("Root غير متاح") },
            text = { Text("لم يتم منح صلاحية Root أو الجهاز غير مروّت. استخدم الفحص السريع أو العميق دون Root.") },
            confirmButton = { TextButton(onClick = { vm.rootState = RootState.Idle }) { Text("حسناً") } },
        )
        is RootState.Choose -> AlertDialog(
            onDismissRequest = { vm.rootState = RootState.Idle },
            title = { Text("اختر القسم للفحص الخام") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Card(Modifier.fillMaxWidth().clickable { vm.startRootCache() }) {
                        Column(Modifier.padding(12.dp)) {
                            Text("فحص الكاش والمصغرات (Root)", fontWeight = FontWeight.Bold)
                            Text("يفحص كاش كل التطبيقات والمعرض بحثاً عن صور وفيديوهات، وهو الأنسب للأجهزة المشفّرة", fontSize = 12.sp)
                        }
                    }
                    rs.partitions.forEach { p ->
                        Card(Modifier.fillMaxWidth().clickable { vm.startRaw(ScanEngines.rootRaw, p) }) {
                            Column(Modifier.padding(12.dp)) {
                                Text(p.label, fontWeight = FontWeight.Bold)
                                Text(Formatter.formatShortFileSize(ctx, p.sizeBytes) + "  " + p.path, fontSize = 12.sp)
                                p.warning?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                                if (p.kind == PartitionKind.USERDATA) Text("يُفضّل حفظ النتائج على بطاقة SD", fontSize = 12.sp)
                                if (p.kind == PartitionKind.SD_CARD) Text("استعادة بأسماء الملفات (FAT32/exFAT) ثم نحت خام", fontSize = 12.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { vm.rootState = RootState.Idle }) { Text("إلغاء") } },
        )
        else -> {}
    }
}

@Composable
private fun HomeScreen(
    vm: MainViewModel, dark: Boolean,
    onQuick: () -> Unit, onDeep: () -> Unit, onRoot: () -> Unit,
    onEngine: (ScanEngine) -> Unit, onPickSd: () -> Unit,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF0F766E), Color(0xFF1D4ED8)))).padding(22.dp),
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ultimate Recovery Pro", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    IconButton(onClick = { vm.setDark(!dark) }) {
                        Icon(if (dark) Icons.Default.LightMode else Icons.Default.DarkMode, "الوضع", tint = Color.White)
                    }
                }
                Text("استعد ذكرياتك المفقودة.", color = Color.White.copy(alpha = 0.9f), fontSize = 16.sp)
            }
        }

        val photos = vm.items.count { it.type.kind == MediaKind.PHOTO }
        val videos = vm.items.count { it.type.kind == MediaKind.VIDEO }
        val intact = vm.items.count { groupOf(it) == 0 }
        val bad = vm.items.count { groupOf(it) in 1..2 }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatCard("صور", photos, Modifier.weight(1f))
            StatCard("فيديو", videos, Modifier.weight(1f))
            StatCard("سليمة", intact, Modifier.weight(1f))
            StatCard("تالفة", bad, Modifier.weight(1f))
        }

        if (vm.scanning) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(vm.stage, fontWeight = FontWeight.Bold)
                    val f = vm.fraction
                    if (f == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else {
                        LinearProgressIndicator(progress = { f.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        Text("${(f * 100).toInt()}%  •  عُثر على ${vm.items.size} ملف")
                    }
                    OutlinedButton(onClick = { vm.cancelScan() }) { Text("إيقاف الفحص") }
                }
            }
        }
        vm.rawWarning?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }

        val enabled = !vm.scanning
        Button(onClick = onQuick, enabled = enabled, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            Icon(Icons.Default.Bolt, null); Spacer8(); Text("فحص سريع", fontSize = 17.sp)
        }
        FilledTonalButton(onClick = onDeep, enabled = enabled, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            Icon(Icons.Default.Search, null); Spacer8(); Text("فحص عميق", fontSize = 17.sp)
        }
        OutlinedButton(onClick = onRoot, enabled = enabled, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            Icon(Icons.Default.Security, null); Spacer8(); Text("فحص مع Root", fontSize = 17.sp)
        }

        Text("محركات إضافية", fontWeight = FontWeight.Bold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val list = listOf(
                "فحص الصور" to ScanEngines.photo, "فحص الفيديو" to ScanEngines.video,
                "فحص بطاقة SD" to ScanEngines.sdCard, "الوسائط المحذوفة" to ScanEngines.deleted,
                "كاش ومصغرات" to ScanEngines.cache,
            )
            items(list) { (label, e) ->
                FilterChip(selected = false, enabled = enabled, onClick = { onEngine(e) }, label = { Text(label) },
                    leadingIcon = { if (e === ScanEngines.sdCard) Icon(Icons.Default.SdCard, null, Modifier.size(18.dp)) })
            }
        }
        TextButton(onClick = onPickSd) {
            Icon(Icons.Default.FolderOpen, null); Spacer8()
            Text(if (vm.sdTree == null) "اختيار مجلد بطاقة SD يدوياً" else "تم اختيار مجلد البطاقة (اضغط للتغيير)")
        }
        Text(
            "لا يرفع التطبيق أي شيء إلى الإنترنت ولا يجمع بيانات. بعض الملفات المحذوفة نهائياً لا يمكن استعادتها على أندرويد الحديث بسبب التشفير وTRIM.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun Spacer8() = Box(Modifier.width(8.dp))

@Composable
private fun StatCard(label: String, n: Int, modifier: Modifier) {
    Card(modifier) {
        Column(Modifier.padding(10.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$n", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            Text(label, fontSize = 12.sp)
        }
    }
}

@Composable
private fun ResultsScreen(vm: MainViewModel, kind: MediaKind, onOpen: (MediaItem) -> Unit) {
    var group by rememberSaveable { mutableIntStateOf(-1) }
    var menu by remember { mutableStateOf(false) }
    val all = vm.items.filter { it.type.kind == kind }
    val filtered = if (group < 0) all else all.filter { groupOf(it) == group }
    val shown = when (vm.sort) {
        SortMode.DATE -> filtered.sortedByDescending { it.dateMillis ?: 0L }
        SortMode.SIZE -> filtered.sortedByDescending { it.size }
        SortMode.NAME -> filtered.sortedBy { it.name.lowercase() }
        SortMode.COMPLETE -> filtered.sortedByDescending { it.report.completeness ?: -1 }
    }
    Column(Modifier.fillMaxSize()) {
        LazyRow(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { FilterChip(selected = group < 0, onClick = { group = -1 }, label = { Text("الكل (${all.size})") }) }
            items(GROUPS.indices.toList()) { g ->
                FilterChip(selected = group == g, onClick = { group = g }, label = { Text("${GROUPS[g]} (${all.count { groupOf(it) == g }})") })
            }
        }
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.selectAll(shown) }) { Text("تحديد الكل") }
            TextButton(onClick = { vm.clearSelection() }) { Text("إلغاء") }
            Box(Modifier.weight(1f))
            Box {
                TextButton(onClick = { menu = true }) { Icon(Icons.Default.Sort, null, Modifier.size(18.dp)); Spacer8(); Text(vm.sort.label) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    SortMode.values().forEach { m -> DropdownMenuItem(text = { Text(m.label) }, onClick = { vm.sort = m; menu = false }) }
                }
            }
            IconButton(onClick = { vm.grid = !vm.grid }) {
                Icon(if (vm.grid) Icons.Default.ViewList else Icons.Default.GridView, "العرض")
            }
        }
        if (shown.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (vm.scanning) "جارٍ الفحص..." else "لا توجد نتائج. شغّل فحصاً من الشاشة الرئيسية.", Modifier.padding(24.dp))
            }
        } else if (vm.grid) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3), modifier = Modifier.padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                gridItems(shown, key = { it.id }) { GridCell(vm, it, onOpen) }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(horizontal = 8.dp)) {
                items(shown, key = { it.id }) { ItemRow(vm, it, onOpen) }
            }
        }
    }
}

@Composable
private fun GridCell(vm: MainViewModel, item: MediaItem, onOpen: (MediaItem) -> Unit) {
    val g = groupOf(item)
    val color = when (g) { 0 -> Color(0xFF16A34A); 1 -> Color(0xFFDC2626); 2 -> Color(0xFFD97706); else -> Color(0xFF6B7280) }
    Box(Modifier.fillMaxWidth().height(120.dp).clickable { onOpen(item) }) {
        Thumb(item, 320, Modifier.fillMaxSize())
        Checkbox(checked = item.id in vm.selected, onCheckedChange = { vm.toggle(item.id) }, modifier = Modifier.align(Alignment.TopStart))
        Box(Modifier.align(Alignment.BottomEnd).padding(4.dp).size(12.dp).clip(RoundedCornerShape(6.dp)).background(color))
        if (item.type.kind == MediaKind.VIDEO)
            Icon(Icons.Default.PlayArrow, null, Modifier.align(Alignment.Center).size(28.dp), tint = Color.White)
    }
}

@Composable
private fun Thumb(item: MediaItem, px: Int, modifier: Modifier) {
    val ctx = LocalContext.current
    val bmp by produceState<android.graphics.Bitmap?>(null, item.id, px) {
        value = withContext(Dispatchers.IO) { Thumbs.load(ctx, item, px) }
    }
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(if (item.type.kind == MediaKind.PHOTO) Icons.Default.Image else Icons.Default.Videocam, null)
    }
}

@Composable
private fun ItemRow(vm: MainViewModel, item: MediaItem, onOpen: (MediaItem) -> Unit) {
    val ctx = LocalContext.current
    val g = groupOf(item)
    val color = when (g) { 0 -> Color(0xFF16A34A); 1 -> Color(0xFFDC2626); 2 -> Color(0xFFD97706); else -> Color(0xFF6B7280) }
    Card(Modifier.fillMaxWidth().clickable { onOpen(item) }) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = item.id in vm.selected, onCheckedChange = { vm.toggle(item.id) })
            Thumb(item, 160, Modifier.size(72.dp))
            Column(Modifier.padding(start = 10.dp).weight(1f)) {
                Text(item.name, maxLines = 1, fontWeight = FontWeight.Bold)
                val date = item.dateMillis?.let { SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(it)) } ?: "—"
                Text("${item.type.label} • ${Formatter.formatShortFileSize(ctx, item.size)} • $date", fontSize = 12.sp)
                Text("${originLabel(item.origin)} • ${GROUPS[g]}", fontSize = 12.sp, color = color)
                item.report.completeness?.let {
                    LinearProgressIndicator(progress = { it / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    Text("اكتمال الملف: $it%", fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun RecoverBar(vm: MainViewModel, pickFolder: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (vm.recovering) {
                Text("جارٍ الاستعادة...")
                LinearProgressIndicator(progress = { vm.recoverProgress }, modifier = Modifier.fillMaxWidth())
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("المحدد: ${vm.selected.size}", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Checkbox(vm.autoRepair, { vm.autoRepair = it })
                    Text("إصلاح تلقائي", fontSize = 12.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = pickFolder, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.FolderOpen, null); Spacer8()
                        Text(if (vm.outTree == null) "مجلد الحفظ: افتراضي" else "مجلد الحفظ: مخصص", maxLines = 1)
                    }
                    Button(onClick = { vm.recoverSelected() }) { Text("استعادة المحدد") }
                }
            }
        }
    }
}

@Composable
private fun PreviewDialog(vm: MainViewModel, item: MediaItem, onClose: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(item.name, maxLines = 1) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Thumb(item, 1024, Modifier.fillMaxWidth().height(280.dp))
                Text("${item.type.label} • ${Formatter.formatShortFileSize(ctx, item.size)} • ${originLabel(item.origin)}")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (groupOf(item) != 0) Icon(Icons.Default.Warning, null, Modifier.size(18.dp))
                    Text(" ${GROUPS[groupOf(item)]}: ${item.report.note}", fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            Row {
                if (item.type.kind == MediaKind.VIDEO) {
                    TextButton(onClick = {
                        try {
                            val uri = when (val s = item.source) {
                                is Source.ContentUri -> Uri.parse(s.uri)
                                is Source.FilePath -> FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", File(s.path))
                            }
                            ctx.startActivity(
                                Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.type.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                            )
                        } catch (e: Exception) { vm.message = "تعذر تشغيل الفيديو (قد يكون تالفاً)" }
                    }) { Icon(Icons.Default.PlayArrow, null); Text("تشغيل") }
                }
                TextButton(onClick = { vm.toggle(item.id); onClose() }) {
                    Text(if (item.id in vm.selected) "إلغاء التحديد" else "تحديد للاستعادة")
                }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("إغلاق") } },
    )
}

@Composable
private fun RecoveredScreen(vm: MainViewModel) {
    var showReport by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(8.dp)) {
        if (vm.results.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("لم تتم استعادة أي ملف بعد") }
            return
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("نجح ${vm.results.count { it.ok }} من ${vm.results.size}", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = { showReport = true }) { Text("عرض التقرير") }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(vm.results) { r ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text((if (r.ok) "✔ " else "✘ ") + r.item.name, fontWeight = FontWeight.Bold)
                        Text(r.message, fontSize = 12.sp)
                    }
                }
            }
        }
    }
    if (showReport) {
        AlertDialog(
            onDismissRequest = { showReport = false },
            title = { Text("تقرير الاستعادة") },
            text = { Text(vm.report ?: "", Modifier.verticalScroll(rememberScrollState()), fontSize = 12.sp) },
            confirmButton = { TextButton(onClick = { showReport = false }) { Text("إغلاق") } },
        )
    }
}
