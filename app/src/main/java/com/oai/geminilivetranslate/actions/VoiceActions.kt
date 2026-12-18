package com.oai.geminilivetranslate.actions

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import androidx.annotation.RequiresApi
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.oai.geminilivetranslate.network.VoiceTool
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Only JPEGs already queued on the live socket contribute to the model's map. */
internal class VoiceActions(
    private val service: ScreenGestureService,
    private val requestRefresh: () -> Unit,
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
    private var active: String? = null
    private var pending: (() -> Unit)? = null
    private var stop: (() -> Unit)? = null
    private val voice = VoiceTurn()
    private var confirmation: Confirmation? = null

    private data class Scene(
        val epoch: Long, val pixels: ScreenSnapshot, val lines: JSONArray,
        val privateScreen: Boolean, val risky: Boolean,
    )
    private data class Confirmation(val command: ScreenCommand, val scene: Scene, val until: Long)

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
        analyze(epoch, { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }) {
            map = it
            drain()
        }
    }

    /** The OCR may return zero lines. The visual comparison remains independent of text. */
    private fun analyze(epoch: Long, load: () -> Bitmap?, done: (Scene?) -> Unit) {
        worker.execute {
            val started = SystemClock.elapsedRealtime()
            val bitmap = runCatching { load() }.getOrNull()
            if (bitmap == null || closed.get()) {
                bitmap?.recycle()
                main.post { done(null) }
                return@execute
            }
            runCatching {
                val w = bitmap.width
                val h = bitmap.height
                val side = ScreenSnapshot.SIDE
                val thumb = Bitmap.createScaledBitmap(bitmap, side, side, true)
                val pixels = IntArray(side * side)
                thumb.getPixels(pixels, 0, side, 0, 0, side, side)
                if (thumb !== bitmap) thumb.recycle()
                val signature = ScreenSnapshot(w, h, pixels)
                reader.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
                    bitmap.recycle()
                    if (closed.get() || !task.isSuccessful) {
                        done(null)
                    } else {
                        val text = task.result
                        val lines = JSONArray()
                        for (block in text.textBlocks) for (line in block.lines) {
                            if (lines.length() >= 64) break
                            val box = line.boundingBox ?: continue
                            lines.put(JSONObject().put("text", line.text.take(120))
                                .put("x", (box.exactCenterX() * 1000 / w).toInt())
                                .put("y", (box.exactCenterY() * 1000 / h).toInt()))
                        }
                        metric("ocrMs=${SystemClock.elapsedRealtime() - started}")
                        done(Scene(epoch, signature, lines, ScreenCommand.privateScreen(text.text),
                            ScreenCommand.needsConfirmation(text.text)))
                    }
                }
            }.onFailure {
                bitmap.recycle()
                main.post { done(null) }
            }
        }
    }

    fun hear(text: String) {
        main.post {
            if (closed.get() || text.isBlank()) return@post
            if (voice.hear(text, SystemClock.elapsedRealtime())) {
                confirmation = null
                stop?.invoke()
            } else pending?.invoke()
        }
    }

    fun cancel() {
        main.post {
            voice.clear()
            pending = null
            active = null
            confirmation = null
            stop = null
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
        val name = fn.optString("name")
        if (id.isBlank() || name.isBlank()) return
        val command = VoiceTool.command(fn, duplex)
        main.post {
            if (closed.get() || !seen.add(id)) return@post
            val started = SystemClock.elapsedRealtime()
            val epoch = service.windowEpoch
            val touch = service.touchEpoch
            fun reply(status: String, data: JSONObject = JSONObject()) {
                metric("result=$status tool=${command?.name ?: "unknown"} durationMs=${SystemClock.elapsedRealtime() - started}")
                send(VoiceTool.respond(duplex, id, name, data.put("status", status)))
            }
            if (command == null) return@post reply("invalid_arguments")
            if (!service.ready()) return@post reply("screen_unavailable")
            if (command.readOnly) {
                if (name == "refresh_screen") {
                    requestRefresh()
                    return@post reply("refresh_requested")
                }
                val scene = map
                if (scene == null || scene.epoch != epoch) return@post reply("map_not_ready")
                if (scene.privateScreen) return@post reply("private_screen")
                return@post reply("ok", JSONObject().put("scale", 1000).put("lines", scene.lines))
            }
            if (active != null) return@post reply("busy")
            active = id
            fun valid() = !closed.get() && active == id
            fun finish(status: String) {
                if (!valid()) return
                active = null
                pending = null
                stop = null
                reply(status)
            }
            stop = { finish("cancelled") }
            // The speech transcript and the model's function call can arrive in either order.
            pending = pendingCommand@{
                val now = SystemClock.elapsedRealtime()
                if (!valid() || !voice.available(now)) return@pendingCommand
                pending = null
                val confirmed = voice.consume()
                val previous = confirmation
                confirmation = null
                val scene = map
                if (Build.VERSION.SDK_INT < 30 || scene == null || scene.epoch != epoch) {
                    requestRefresh()
                    finish("scene_changed")
                    return@pendingCommand
                }
                val accepted = confirmed && previous != null && previous.until >= now &&
                    previous.command.sameTarget(command) && previous.scene.epoch == epoch &&
                    previous.scene.pixels.matches(scene.pixels, command)
                if (confirmed && !accepted) {
                    finish("confirmation_expired")
                    return@pendingCommand
                }
                fun stable() = valid() && service.ready() && service.windowEpoch == epoch &&
                    service.touchEpoch == touch && SystemClock.elapsedRealtime() - started < 4500
                if (!stable()) {
                    finish("scene_changed")
                    return@pendingCommand
                }
                capture(epoch) { fresh ->
                    if (!valid()) return@capture
                    if (fresh == null || !stable() || !scene.pixels.matches(fresh.pixels, command)) {
                        requestRefresh()
                        finish("scene_changed")
                    } else if (!command.navigation && (scene.privateScreen || fresh.privateScreen)) {
                        finish("private_screen")
                    } else if (!command.navigation && !accepted && (command.sensitive || scene.risky || fresh.risky)) {
                        confirmation = Confirmation(command, fresh, SystemClock.elapsedRealtime() + 20000)
                        finish("confirmation_required")
                    } else {
                        runCatching {
                            metric("dispatchMs=${SystemClock.elapsedRealtime() - started}")
                            service.perform(command, fresh.pixels.width, fresh.pixels.height) {
                                if (valid() && it == "sent_unverified") requestRefresh()
                                finish(it)
                            }
                        }.onFailure { finish("failed") }
                    }
                }
            }
            pending?.invoke()
            main.postDelayed({ if (pending != null) finish("repeat_direct_command") }, 2000)
            main.postDelayed({ finish("timeout_unverified") }, 8500)
        }
    }

    /** This snapshot is only used locally to verify the target and obtain physical dimensions. */
    @RequiresApi(30)
    private fun capture(epoch: Long, done: (Scene?) -> Unit) {
        val callback = object : AccessibilityService.TakeScreenshotCallback {
            override fun onFailure(errorCode: Int) = done(null)
            override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                val buffer = screenshot.hardwareBuffer
                if (closed.get()) {
                    buffer.close()
                    return
                }
                analyze(epoch, {
                    buffer.use {
                        val hw = Bitmap.wrapHardwareBuffer(it, screenshot.colorSpace) ?: return@use null
                        try { hw.copy(Bitmap.Config.ARGB_8888, false) } finally { hw.recycle() }
                    }
                }, done)
            }
        }
        runCatching { service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, callback) }
            .onFailure { done(null) }
    }
}
