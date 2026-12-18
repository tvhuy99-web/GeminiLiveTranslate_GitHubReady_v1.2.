package com.oai.geminilivetranslate.actions

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import androidx.annotation.RequiresApi
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.oai.geminilivetranslate.network.VoiceTool
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One per opt-in screen session. All command state lives on main. Pixels never enter a tool reply. */
internal class VoiceActions(
    private val service: ScreenGestureService,
    private val metric: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val reader = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val closed = AtomicBoolean()
    private val latest = AtomicReference<ByteArray?>()
    private val reading = AtomicBoolean()
    private val seen = mutableSetOf<String>()
    private var map: Scene? = null
    private var spoken = ""
    private var lastMention: ScreenCommand.Item? = null
    private var mentionAt = 0L
    private var mentionEpoch = -1L
    private var description = ""
    private var newTurn = true
    private var stopReply: (() -> Unit)? = null
    private var heardAt = 0L
    private var active: String? = null
    private var pending: (() -> Unit)? = null
    private var serial = 0L

    private data class Scene(val epoch: Long, val ratio: Float, val items: List<ScreenCommand.Item>)

    // The capture callback only replaces a reference. Never queue a backlog of stale JPEGs.
    fun offer(jpeg: ByteArray) {
        if (closed.get()) return
        latest.set(jpeg)
        if (reading.compareAndSet(false, true)) main.post { drain() }
    }

    private fun drain() {
        if (closed.get()) return
        val bytes = latest.getAndSet(null)
        if (bytes == null) {
            reading.set(false)
            if (latest.get() != null && reading.compareAndSet(false, true)) main.post { drain() }
            return
        }
        val epoch = service.windowEpoch
        worker.execute {
            val bitmap = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            main.post {
                recognize(bitmap, epoch) {
                    map = it
                    drain()
                }
            }
        }
    }

    private fun recognize(bitmap: Bitmap?, epoch: Long, done: (Scene?) -> Unit) {
        if (bitmap == null || closed.get()) {
            bitmap?.recycle()
            done(null)
            return
        }
        val started = SystemClock.elapsedRealtime()
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        runCatching {
            reader.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
                bitmap.recycle()
                val items = if (task.isSuccessful) task.result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                    val box = line.boundingBox ?: return@mapNotNull null
                    ScreenCommand.Item(ScreenCommand.clean(line.text), box.exactCenterX() / w, box.exactCenterY() / h)
                } else null
                metric("ocrMs=${SystemClock.elapsedRealtime() - started}")
                done(if (closed.get() || items == null) null else Scene(epoch, w / h, items))
            }
        }.onFailure {
            bitmap.recycle()
            done(null)
        }
    }

    fun describe(chunk: String) {
        main.post {
            if (closed.get()) return@post
            description = (if (newTurn) chunk else description + chunk).takeLast(400)
            newTurn = false
            lastMention = map?.let { ScreenCommand.reference(it.items, description) }
            mentionAt = SystemClock.elapsedRealtime()
            mentionEpoch = service.windowEpoch
        }
    }

    fun endTurn() { main.post { newTurn = true } }

    fun hear(text: String) {
        main.post {
            if (closed.get()) return@post
            if (ScreenCommand.clean(text) in setOf("dừng", "hủy", "stop", "dừng lại")) {
                stopReply?.invoke()
                spoken = ""
                return@post
            }
            val now = SystemClock.elapsedRealtime()
            if (now - heardAt > 1800 || ScreenCommand.parse(spoken) != null) spoken = ""
            spoken = (spoken + text).take(160)
            heardAt = now
            if (ScreenCommand.clean(spoken) in setOf("dừng", "hủy", "stop", "dừng lại")) {
                stopReply?.invoke()
                spoken = ""
            } else pending?.invoke()
        }
    }

    fun cancel() {
        main.post {
            serial++
            stopReply = null
            lastMention = null
            description = ""
            pending = null
            active = null
            spoken = ""
        }
    }

    fun close() {
        closed.set(true)
        latest.set(null)
        cancel()
        main.post {
            map = null
            reader.close()
            worker.shutdown()
        }
    }

    fun call(fn: JSONObject, duplex: Boolean, send: (String) -> Unit) {
        val id = fn.optString(if (duplex) "call_id" else "id")
        if (id.isBlank() || fn.optString("name") != VoiceTool.NAME) return
        val command = VoiceTool.command(fn, duplex)
        main.post {
            if (closed.get() || !seen.add(id)) return@post
            fun reply(status: String) = send(VoiceTool.respond(duplex, id, status))
            fun reject(reason: String) {
                metric("result=$reason")
                reply(reason)
            }
            if (command == null) return@post reject("unsupported_command")
            if (active != null) return@post reject("busy")
            if (!service.ready()) return@post reject("screen_unavailable")
            active = id
            val token = ++serial
            val epoch = service.windowEpoch
            val touches = service.touchEpoch
            val start = SystemClock.elapsedRealtime()
            fun valid() = !closed.get() && serial == token && active == id
            fun finish(status: String) {
                if (!valid()) return
                stopReply = null
                active = null
                pending = null
                spoken = ""
                metric("result=$status durationMs=${SystemClock.elapsedRealtime() - start}")
                reply(status)
            }
            stopReply = { finish("cancelled") }
            // Transcriptions and tool calls may arrive in either order.
            pending = pendingCommand@{
                if (valid() && SystemClock.elapsedRealtime() - heardAt < 4500 &&
                    ScreenCommand.parse(spoken) == command) {
                    pending = null
                    spoken = ""
                    val original = map
                    if (android.os.Build.VERSION.SDK_INT < 30 || original == null || original.epoch != epoch) {
                        finish("scene_changed")
                    } else {
                        val resolved = if (command == "refer") {
                            val item = lastMention
                            if (item == null || epoch != mentionEpoch || start - mentionAt !in 0L..10000L ||
                                ScreenCommand.target(original.items, item.label)?.let { ScreenCommand.same(item, it) } != true) {
                                finish("ask_for_label")
                                return@pendingCommand
                            }
                            "tap:${item.label}"
                        } else command
                        lastMention = null
                        verify(resolved, original, start, {
                            valid() && service.touchEpoch == touches && service.windowEpoch == epoch && SystemClock.elapsedRealtime() - start < 3200
                        }, ::finish)
                    }
                }
            }
            pending?.invoke()
            main.postDelayed({ if (pending != null) finish("repeat_direct_command") }, 1500)
            main.postDelayed({ finish("timeout_unverified") }, 4000)
        }
    }

    @RequiresApi(30)
    private fun verify(command: String, original: Scene, started: Long, valid: () -> Boolean, finish: (String) -> Unit) {
        if (!valid() || !service.ready()) return finish("scene_changed")
        if (ScreenCommand.restricted(original.items)) return finish("sensitive_screen")
        val label = command.removePrefix("tap:")
        val target = ScreenCommand.target(original.items, label)
        if (command.startsWith("tap:") && target == null) return finish("missing_or_ambiguous")
        val bounds = service.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val w = bounds.width()
        val h = bounds.height()
        if (kotlin.math.abs(original.ratio - w.toFloat() / h) > 0.008f) return finish("display_changed")
        val callback = object : AccessibilityService.TakeScreenshotCallback {
            override fun onFailure(errorCode: Int) = finish("screen_unavailable")
            override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                val buffer = screenshot.hardwareBuffer
                if (!valid() || buffer.width != w || buffer.height != h) {
                    buffer.close()
                    finish("display_changed")
                    return
                }
                worker.execute {
                    val bitmap = runCatching {
                        buffer.use {
                            val hw = Bitmap.wrapHardwareBuffer(it, screenshot.colorSpace) ?: return@use null
                            try { hw.copy(Bitmap.Config.ARGB_8888, false) } finally { hw.recycle() }
                        }
                    }.getOrNull()
                    main.post {
                        recognize(bitmap, original.epoch) { fresh ->
                            if (!valid() || fresh == null || fresh.items.isEmpty() || !service.ready()) {
                                finish("scene_changed")
                            } else if (ScreenCommand.restricted(fresh.items)) {
                                finish("sensitive_screen")
                            } else {
                                val current = ScreenCommand.target(fresh.items, label)
                                val matches = if (target != null) {
                                    current != null && ScreenCommand.same(target, current)
                                } else original.items.isNotEmpty() && original.items.size == fresh.items.size &&
                                    original.items.zip(fresh.items).all { (a, b) -> ScreenCommand.same(a, b) }
                                if (!matches) finish("scene_changed")
                                else {
                                    val point = if (target == null) null else current
                                    runCatching {
                                        metric("dispatchMs=${SystemClock.elapsedRealtime() - started}")
                                        service.perform(command, (point?.x ?: .5f) * w, (point?.y ?: .5f) * h, finish)
                                    }.onFailure { finish("failed") }
                                }
                            }
                        }
                    }
                }
            }
        }
        runCatching { service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, callback) }
            .onFailure { finish("screen_unavailable") }
    }
}
