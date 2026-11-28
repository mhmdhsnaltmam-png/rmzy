package com.urp.app

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.urp.core.MediaItem
import com.urp.recovery.RecoveryManager
import com.urp.recovery.RecoveryResult
import com.urp.scanner.RawOutput
import com.urp.scanner.RawPartition
import com.urp.scanner.RootShell
import com.urp.scanner.ScanEngine
import com.urp.scanner.ScanEngines
import com.urp.scanner.ScanEvent
import com.urp.scanner.ScanRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SortMode(val label: String) { DATE("الأحدث"), SIZE("الأكبر"), NAME("الاسم"), COMPLETE("الأكثر اكتمالاً") }

sealed interface RootState {
    data object Idle : RootState
    data object Checking : RootState
    data object NoRoot : RootState
    data class Choose(val partitions: List<RawPartition>) : RootState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("urp", Context.MODE_PRIVATE)

    var darkMode by mutableStateOf(if (prefs.contains("dark")) prefs.getBoolean("dark", true) else null)
        private set
    var outTree by mutableStateOf(prefs.getString("out", null)?.let { Uri.parse(it) })
        private set
    var sdTree by mutableStateOf<Uri?>(null)
        private set

    var scanning by mutableStateOf(false)
        private set
    var stage by mutableStateOf("")
        private set
    var fraction by mutableStateOf<Float?>(0f)
        private set
    var message by mutableStateOf<String?>(null)
    var rootState by mutableStateOf<RootState>(RootState.Idle)
    var rawWarning by mutableStateOf<String?>(null)
        private set

    val items = mutableStateListOf<MediaItem>()
    val selected = mutableStateListOf<String>()
    val results = mutableStateListOf<RecoveryResult>()
    var report by mutableStateOf<String?>(null)
        private set
    var recovering by mutableStateOf(false)
        private set
    var recoverProgress by mutableFloatStateOf(0f)
        private set
    var autoRepair by mutableStateOf(true)
    var sort by mutableStateOf(SortMode.DATE)
    var grid by mutableStateOf(true)

    private var job: Job? = null

    fun setDark(v: Boolean) { darkMode = v; prefs.edit().putBoolean("dark", v).apply() }

    fun chooseOutTree(u: Uri) { outTree = u; prefs.edit().putString("out", u.toString()).apply() }

    fun chooseSdTree(u: Uri) { sdTree = u }

    fun toggle(id: String) { if (!selected.remove(id)) selected.add(id) }

    fun selectAll(list: List<MediaItem>) { list.forEach { if (it.id !in selected) selected.add(it.id) } }

    fun clearSelection() = selected.clear()

    fun startScan(engine: ScanEngine, req: ScanRequest = ScanRequest(sdTree = sdTree)) {
        if (scanning) return
        items.clear(); selected.clear(); message = null
        scanning = true; stage = engine.title; fraction = null
        job = viewModelScope.launch {
            engine.run(getApplication(), req).collect { e ->
                when (e) {
                    is ScanEvent.Progress -> { stage = e.stage; fraction = e.fraction }
                    is ScanEvent.Found -> if (items.none { it.id == e.item.id }) items.add(e.item)
                    is ScanEvent.Error -> message = "توقف الفحص: ${e.message}"
                    is ScanEvent.Done -> message = "اكتمل الفحص: ${items.size} ملف"
                }
            }
            scanning = false; fraction = 1f
        }
    }

    fun cancelScan() {
        job?.cancel(); scanning = false; message = "أُوقف الفحص (${items.size} ملف)"
    }

    /** يُستدعى بعد موافقة المستخدم الصريحة على استخدام Root. */
    fun prepareRoot() {
        rootState = RootState.Checking
        viewModelScope.launch {
            val parts = withContext(Dispatchers.IO) {
                if (RootShell.isRootAvailable()) RootShell.listPartitions() else null
            }
            rootState = when {
                parts == null -> RootState.NoRoot
                parts.isEmpty() -> RootState.NoRoot.also { message = "تم اكتشاف Root لكن لا توجد أقسام قابلة للقراءة" }
                else -> RootState.Choose(parts)
            }
        }
    }

    fun startRaw(engine: ScanEngine, p: RawPartition) {
        val (dir, warn) = RawOutput.choose(getApplication(), p)
        rawWarning = warn
        rootState = RootState.Idle
        startScan(engine, ScanRequest(partition = p, rawOutDir = dir))
    }

    fun startRootCache() {
        rootState = RootState.Idle
        startScan(ScanEngines.rootCache, ScanRequest(rawOutDir = RawOutput.cacheDir(getApplication())))
    }

    fun recoverSelected() {
        val chosen = items.filter { it.id in selected }
        if (chosen.isEmpty() || recovering) return
        recovering = true; recoverProgress = 0f
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                RecoveryManager(getApplication()).recover(chosen, outTree, autoRepair) { i, n ->
                    recoverProgress = i.toFloat() / n.coerceAtLeast(1)
                }
            }
            results.addAll(0, outcome.results)
            report = outcome.report
            message = "اكتملت الاستعادة إلى: ${outcome.destLabel}"
            selected.clear(); recovering = false
        }
    }
}
