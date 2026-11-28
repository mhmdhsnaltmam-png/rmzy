package com.urp.scanner

import android.content.Context
import android.net.Uri
import com.urp.core.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import java.io.File

sealed interface ScanEvent {
    data class Progress(val stage: String, val fraction: Float?) : ScanEvent
    data class Found(val item: MediaItem) : ScanEvent
    data class Error(val message: String) : ScanEvent
    data class Done(val scanned: Long) : ScanEvent
}

interface ScanSink {
    fun item(i: MediaItem)
    fun progress(stage: String, fraction: Float?)
    fun cancelled(): Boolean
}

data class ScanRequest(
    val partition: RawPartition? = null,
    val rawOutDir: File? = null,
    val sdTree: Uri? = null,
)

interface ScanEngine {
    val id: String
    val title: String
    val needsAllFiles: Boolean
    fun run(ctx: Context, req: ScanRequest): Flow<ScanEvent>
}

abstract class BaseEngine : ScanEngine {
    protected abstract fun execute(ctx: Context, req: ScanRequest, sink: ScanSink)

    override fun run(ctx: Context, req: ScanRequest): Flow<ScanEvent> = channelFlow {
        val scope = this
        var lastSent = 0L
        var lastFraction = -1f
        val sink = object : ScanSink {
            override fun item(i: MediaItem) {
                trySendBlocking(ScanEvent.Found(i))
            }

            override fun progress(stage: String, fraction: Float?) {
                val now = System.currentTimeMillis()
                val changed = fraction == null || fraction - lastFraction >= 0.005f
                if (now - lastSent >= 100 && changed || fraction == 1f) {
                    lastSent = now
                    lastFraction = fraction ?: lastFraction
                    trySendBlocking(ScanEvent.Progress(stage, fraction))
                }
            }

            override fun cancelled() = !scope.isActive
        }
        try {
            execute(ctx, req, sink)
            send(ScanEvent.Done(0))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            send(ScanEvent.Error(e.message ?: e.javaClass.simpleName))
        }
    }.flowOn(Dispatchers.IO)
}
