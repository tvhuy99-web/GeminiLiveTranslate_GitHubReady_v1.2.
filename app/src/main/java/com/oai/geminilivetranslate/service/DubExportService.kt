package com.oai.geminilivetranslate.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.oai.geminilivetranslate.R
import com.oai.geminilivetranslate.audio.RobustTtsEngine
import com.oai.geminilivetranslate.core.AppPreferences
import com.oai.geminilivetranslate.core.SessionLogger
import com.oai.geminilivetranslate.core.SubtitleStore
import com.oai.geminilivetranslate.ui.DubExport
import com.oai.geminilivetranslate.ui.DubOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Foreground Service keeping MP4 dubbing exports alive across screen rotation,
 * leaving the app, or Activity recreation.
 */
class DubExportService : Service() {
    data class ExportState(
        val running: Boolean = false,
        val statusText: String = "",
        val lastMessage: String? = null,
        val isError: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var exportJob: Job? = null
    private lateinit var logger: SessionLogger
    private lateinit var ttsEngine: RobustTtsEngine

    override fun onCreate() {
        super.onCreate()
        logger = SessionLogger(this, AppPreferences(this))
        ttsEngine = RobustTtsEngine(this, logger)
        ensureChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val request = pendingRequest
                pendingRequest = null
                if (request != null && exportJob?.isActive != true) {
                    startForegroundCompat("Đang xuất video lồng tiếng 0%")
                    exportJob = scope.launch { runExport(request) }
                }
            }
            ACTION_CANCEL -> {
                exportJob?.cancel()
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runExport(req: ExportRequest) {
        _state.value = ExportState(running = true, statusText = "Đang xuất 0%")
        val work = File(cacheDir, "dub-${UUID.randomUUID()}")
        try {
            check(work.mkdirs()) { "Không tạo được thư mục tạm" }
            val ready = withContext(Dispatchers.Main) {
                waitForTtsReady()
            }
            check(ready) { "Bộ đọc TTS chưa sẵn sàng" }

            val output = File(work, "output.${req.options.format.name.lowercase()}")
            DubExport(req.options).render(
                this@DubExportService, req.source, req.cues, ttsEngine, work, output,
            ) { pct ->
                val text = "Đang xuất $pct%"
                _state.value = ExportState(running = true, statusText = text)
                updateNotification("Đang xuất video lồng tiếng $pct%")
            }

            _state.value = ExportState(running = true, statusText = "Đang lưu tệp...")
            updateNotification("Đang lưu tệp...")
            withContext(Dispatchers.IO) {
                check(output.length() > 0) { "Tệp xuất rỗng" }
                val stream = contentResolver.openOutputStream(req.target, "wt")
                    ?: error("Không lưu được tệp")
                stream.use { out -> output.inputStream().use { it.copyTo(out) } }
            }
            _state.value = ExportState(
                running = false,
                statusText = "Đã lưu tệp",
                lastMessage = "Đã lưu tệp",
                isError = false,
            )
        } catch (cancelled: CancellationException) {
            _state.value = ExportState(
                running = false,
                statusText = "Đã hủy xuất video",
                lastMessage = "Đã hủy xuất video",
                isError = false,
            )
            throw cancelled
        } catch (error: Exception) {
            logger.log(0, TAG, "Xuất video thất bại", error)
            val message = error.cause?.message ?: error.message ?: "Lỗi xuất video"
            _state.value = ExportState(
                running = false,
                statusText = message,
                lastMessage = message,
                isError = true,
            )
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { work.deleteRecursively() }
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
        }
    }

    private suspend fun waitForTtsReady(): Boolean {
        val deferred = kotlinx.coroutines.CompletableDeferred<Boolean>()
        ttsEngine.initialize { ok, _ ->
            if (!deferred.isCompleted) deferred.complete(ok)
        }
        return kotlinx.coroutines.withTimeoutOrNull(15_000L) { deferred.await() } == true
    }

    private fun startForegroundCompat(contentText: String) {
        val notif = buildNotification(contentText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIF_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_app)
            .setContentTitle("Gemini Live Translate")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Xuất video lồng tiếng",
                NotificationManager.IMPORTANCE_LOW,
            )
            manager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        exportJob?.cancel()
        scope.cancel()
        runCatching { ttsEngine.shutdown() }
        super.onDestroy()
    }

    internal data class ExportRequest(
        val source: Uri,
        val target: Uri,
        val cues: List<SubtitleStore.Cue>,
        val options: DubOptions,
    )

    companion object {
        private const val TAG = "DubExportService"
        private const val CHANNEL_ID = "dub_export_channel"
        private const val NOTIF_ID = 4102
        const val ACTION_START = "com.oai.geminilivetranslate.action.DUB_EXPORT_START"
        const val ACTION_CANCEL = "com.oai.geminilivetranslate.action.DUB_EXPORT_CANCEL"

        private val _state = MutableStateFlow(ExportState())
        val state: StateFlow<ExportState> = _state.asStateFlow()

        @Volatile
        private var pendingRequest: ExportRequest? = null

        internal fun start(context: Context, request: ExportRequest) {
            pendingRequest = request
            val intent = Intent(context, DubExportService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun consumeLastMessage() {
            val cur = _state.value
            if (cur.lastMessage != null) {
                _state.value = cur.copy(lastMessage = null)
            }
        }
    }
}
