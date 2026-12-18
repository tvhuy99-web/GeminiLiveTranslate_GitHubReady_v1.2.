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
internal class VoiceActions(private val service: ScreenGestureService) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val reader = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val closed = AtomicBoolean()
    private val latest = AtomicReference<ByteArray?>()
    private val reading = AtomicBoolean()
    private val seen = mutableSetOf<String>()
    private var map: Scene? = null
    private var spoken = ""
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
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        runCatching {
            reader.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
                bitmap.recycle()
                val items = if (task.isSuccessful) task.result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                    val box = line.boundingBox ?: return@mapNotNull null
                    ScreenCommand.Item(ScreenCommand.clean(line.text), box.exactCenterX() / w, box.exactCenterY() / h)
                } else null
                done(if (closed.get() || items == null) null else Scene(epoch, w / h, items))
            }
        }.onFailure {
            bitmap.recycle()
            done(null)
        }
    }

    fun hear(text: String) {
        main.post {
            if (closed.get()) return@post
            val now = SystemClock.elapsedRealtime()
            if (now - heardAt > 1800 || ScreenCommand.parse(spoken) != null) spoken = ""
            spoken = (spoken + text).take(160)
            heardAt = now
            if (ScreenCommand.clean(spoken) in setOf("dừng", "hủy", "stop", "dừng lại")) {
                cancel()
            } else pending?.invoke()
        }
    }

    fun cancel() {
        main.post {
            serial++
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
        val args = fn.opt(if (duplex) "arguments" else "args")
        val command = runCatching {
            ScreenCommand.parse((args as? JSONObject ?: JSONObject(args.toString())).optString("command"))
        }.getOrNull()
        main.post {
            if (closed.get() || !seen.add(id)) return@post
            fun reply(status: String) = send(VoiceTool.respond(duplex, id, status))
            if (command == null || active != null || !service.ready()) {
                reply("blocked_or_busy")
                return@post
            }
            active = id
            val token = ++serial
            val epoch = service.windowEpoch
            val start = SystemClock.elapsedRealtime()
            fun valid() = !closed.get() && serial == token && active == id
            fun finish(status: String) {
                if (!valid()) return
                active = null
                pending = null
                spoken = ""
                reply(status)
            }
            // Transcriptions and tool calls may arrive in either order.
            pending = {
                if (valid() && SystemClock.elapsedRealtime() - heardAt < 4500 &&
                    ScreenCommand.parse(spoken) == command) {
                    pending = null
                    spoken = ""
                    val original = map
                    if (android.os.Build.VERSION.SDK_INT < 30 || original == null || original.epoch != epoch) {
                        finish("scene_changed")
                    } else {
                        verify(command, original, {
                            valid() && service.windowEpoch == epoch && SystemClock.elapsedRealtime() - start < 3200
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
    private fun verify(command: String, original: Scene, valid: () -> Boolean, finish: (String) -> Unit) {
        if (!valid() || !service.ready()) return finish("scene_changed")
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
                            } else {
                                val matches = if (target != null) {
                                    ScreenCommand.target(fresh.items, label)?.let { ScreenCommand.same(target, it) } == true
                                } else original.items.isNotEmpty() && original.items.size == fresh.items.size &&
                                    original.items.zip(fresh.items).all { (a, b) -> ScreenCommand.same(a, b) }
                                if (!matches) finish("scene_changed")
                                else service.perform(command, (target?.x ?: .5f) * w, (target?.y ?: .5f) * h, finish)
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
