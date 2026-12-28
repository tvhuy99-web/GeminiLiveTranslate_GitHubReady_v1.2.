package com.oai.geminilivetranslate.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import cn.enaium.webrtc.aec3.Aec3AudioBuffer
import cn.enaium.webrtc.aec3.Aec3Config
import cn.enaium.webrtc.aec3.Aec3EchoControl
import cn.enaium.webrtc.aec3.Aec3Environment
import cn.enaium.webrtc.aec3.Aec3Factory
import cn.enaium.webrtc.aec3.createAec3AudioBuffer
import cn.enaium.webrtc.aec3.createAec3Config
import cn.enaium.webrtc.aec3.createAec3EchoControl
import cn.enaium.webrtc.aec3.createAec3Environment
import cn.enaium.webrtc.aec3.createAec3FactoryWithConfig
import com.oai.geminilivetranslate.core.SessionLogger
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal class FullDuplexVoiceProcessor(
    context: Context,
    private val logger: SessionLogger? = null,
    private val tag: String = "FullDuplexVoice",
    private val mode: Mode = Mode.FULL_DUPLEX,
) : AutoCloseable {
    enum class Mode {
        FULL_DUPLEX,
        HALF_DUPLEX_ECHO_GATE,
    }

    data class CaptureResult(
        val pcm16kToSend: ByteArray?,
        val speechActive: Boolean,
        val speechJustStarted: Boolean,
        val speechJustEnded: Boolean,
    )

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val closed = AtomicBoolean(false)
    private val aecLock = Any()

    private var aecConfig: Aec3Config? = null
    private var aecEnv: Aec3Environment? = null
    private var aecFactory: Aec3Factory? = null
    private var echoControl: Aec3EchoControl? = null
    private var renderBuffer: Aec3AudioBuffer? = null
    private var captureBuffer: Aec3AudioBuffer? = null
    private var sileroVad: SileroVadEngine? = null

    val isAec3Active: Boolean
        get() = echoControl != null && !closed.get()

    val isVadActive: Boolean
        get() = sileroVad != null && !closed.get()

    // 24 kHz -> 16 kHz (3:2) render resampler state (protected by aecLock)
    private val renderCarry = FloatArray(2)
    private var renderCarryCount = 0
    private val renderFrame160 = FloatArray(AEC3_FRAME_SAMPLES)
    private var renderFrameFill = 0

    // 16 kHz capture 10ms framing state (capture thread only)
    private val captureFrame160 = FloatArray(AEC3_FRAME_SAMPLES)
    private var captureFrameFill = 0

    // Silero VAD 512-sample accumulator (capture thread only)
    private val vadWindow = FloatArray(SileroVadEngine.WINDOW_SAMPLES)
    private var vadWindowFill = 0

    // Pre-roll ring buffer (250 ms @ 16 kHz mono 16-bit = 8,000 bytes)
    private val preRollBuffer = ByteArray(PRE_ROLL_BYTES)
    private var preRollHead = 0
    private var preRollSize = 0

    private var speechActive = false
    private var consecutiveSpeechWindows = 0
    private var lastSpeechDetectedAtMs = 0L

    private val echoGate = HalfDuplexEchoGate(playbackTailMs = PLAYBACK_TAIL_MS)
    private val lastPlaybackWrittenAtMs = AtomicLong(0L)
    private val lastRouteCheckAtMs = AtomicLong(0L)
    @Volatile private var cachedHeadsetConnected = false
    private val passedChunks = AtomicLong(0L)
    private val suppressedChunks = AtomicLong(0L)
    private val renderFramesFed = AtomicLong(0L)
    private val captureFramesProcessed = AtomicLong(0L)

    init {
        cachedHeadsetConnected = queryExternalOutputConnected()
        lastRouteCheckAtMs.set(SystemClock.elapsedRealtime())
        if (mode == Mode.FULL_DUPLEX) {
            initAec3()
            sileroVad = SileroVadEngine.createOrNull(appContext, logger, tag)
        }
        logger?.log(
            2,
            tag,
            "FULL_DUPLEX_READY mode=${mode.name.lowercase()} aec3=$isAec3Active sileroVad=$isVadActive headset=$cachedHeadsetConnected",
        )
    }

    private fun initAec3() {
        runCatching {
            val config = createAec3Config().apply {
                setDelayDefaultDelay(DEFAULT_DELAY_BLOCKS)
                setFilterInitialStateSeconds(0.5f)
                setFilterConservativeInitialPhase(false)
            }
            val env = createAec3Environment()
            val factory = createAec3FactoryWithConfig(config)
            val ec = createAec3EchoControl(factory, env, SAMPLE_RATE, 1, 1)
            val render = createAec3AudioBuffer(SAMPLE_RATE, 1)
            val capture = createAec3AudioBuffer(SAMPLE_RATE, 1)
            aecConfig = config
            aecEnv = env
            aecFactory = factory
            echoControl = ec
            renderBuffer = render
            captureBuffer = capture
        }.onFailure { error ->
            releaseAec3Locked()
            logger?.log(1, tag, "Không khởi tạo được WebRTC AEC3; dùng fallback hệ thống", error)
        }
    }

    fun isPlaybackActive(nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        if (mode == Mode.HALF_DUPLEX_ECHO_GATE) {
            return echoGate.isPlaybackActive(nowMs)
        }
        val last = lastPlaybackWrittenAtMs.get()
        return last > 0L && nowMs - last <= PLAYBACK_TAIL_MS
    }

    fun markExternalPlayback(durationMs: Long) {
        if (closed.get() || durationMs <= 0L) return
        val now = SystemClock.elapsedRealtime()
        echoGate.markExternalPlayback(now, durationMs)
        lastPlaybackWrittenAtMs.set(now + durationMs)
    }

    fun isHeadsetConnected(): Boolean {
        val now = SystemClock.elapsedRealtime()
        val last = lastRouteCheckAtMs.get()
        if (now - last >= ROUTE_CHECK_INTERVAL_MS && lastRouteCheckAtMs.compareAndSet(last, now)) {
            cachedHeadsetConnected = queryExternalOutputConnected()
        }
        return cachedHeadsetConnected
    }

    fun onPlaybackPcm24k(data: ByteArray, offset: Int, length: Int, hardwareDelayMs: Int) {
        if (closed.get() || length < 2) return
        val now = SystemClock.elapsedRealtime()
        val audible = hasAudibleSignal(data, offset, length)
        if (audible) {
            lastPlaybackWrittenAtMs.set(now)
            echoGate.onPlaybackChunk(now, hardwareDelayMs, true)
        }
        if (mode == Mode.HALF_DUPLEX_ECHO_GATE || isHeadsetConnected()) return
        val ec = echoControl ?: return
        val rBuf = renderBuffer ?: return

        synchronized(aecLock) {
            if (closed.get() || echoControl == null) return
            ec.setAudioBufferDelay(hardwareDelayMs.coerceIn(0, MAX_AEC_DELAY_MS))
            val end = offset + length
            var pos = offset
            while (pos + 1 < end) {
                val lo = data[pos].toInt() and 0xFF
                val hi = data[pos + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort().toFloat()
                pos += 2
                when (renderCarryCount) {
                    0 -> {
                        renderCarry[0] = sample
                        renderCarryCount = 1
                    }
                    1 -> {
                        renderCarry[1] = sample
                        renderCarryCount = 2
                    }
                    else -> {
                        // Exact 3:2 decimation from 24 kHz -> 16 kHz
                        pushRenderSampleLocked(renderCarry[0], ec, rBuf)
                        pushRenderSampleLocked(0.5f * (renderCarry[1] + sample), ec, rBuf)
                        renderCarryCount = 0
                    }
                }
            }
        }
    }

    private fun pushRenderSampleLocked(sample: Float, ec: Aec3EchoControl, rBuf: Aec3AudioBuffer) {
        renderFrame160[renderFrameFill++] = sample
        if (renderFrameFill == AEC3_FRAME_SAMPLES) {
            rBuf.writeChannel(0, renderFrame160)
            ec.analyzeRender(rBuf)
            renderFrameFill = 0
            renderFramesFed.incrementAndGet()
        }
    }

    fun processCapturePcm16k(
        pcm16kMono: ByteArray,
        length: Int = pcm16kMono.size,
        emitSilenceWhenIdle: Boolean = false,
    ): CaptureResult {
        if (closed.get() || length < 2) {
            return CaptureResult(null, speechActive = false, speechJustStarted = false, speechJustEnded = false)
        }
        val headset = isHeadsetConnected()
        val now = SystemClock.elapsedRealtime()
        if (mode == Mode.HALF_DUPLEX_ECHO_GATE) {
            val decision = echoGate.evaluateCapture(now, headset)
            return if (decision.gateClosed) {
                suppressedChunks.incrementAndGet()
                CaptureResult(
                    pcm16kToSend = if (emitSilenceWhenIdle) ByteArray(length) else null,
                    speechActive = false,
                    speechJustStarted = false,
                    speechJustEnded = decision.speechJustEnded,
                )
            } else {
                passedChunks.incrementAndGet()
                CaptureResult(
                    pcm16kToSend = pcm16kMono.copyOf(length),
                    speechActive = true,
                    speechJustStarted = decision.speechJustStarted,
                    speechJustEnded = false,
                )
            }
        }
        val playbackActive = isPlaybackActive(now)
        val cleanedOut = ByteArrayOutputStream(length)
        val wasSpeechActive = speechActive

        var pos = 0
        while (pos + 1 < length) {
            val lo = pcm16kMono[pos].toInt() and 0xFF
            val hi = pcm16kMono[pos + 1].toInt()
            captureFrame160[captureFrameFill++] = ((hi shl 8) or lo).toShort().toFloat()
            pos += 2

            if (captureFrameFill == AEC3_FRAME_SAMPLES) {
                captureFrameFill = 0
                val processed = processCaptureFrame160(headset)
                val rms = computeRms(processed)
                appendFloatsAsPcm16(processed, cleanedOut)
                feedVadAndUpdateState(processed, rms, playbackActive, headset, now)
            }
        }

        val cleanedBytes = cleanedOut.toByteArray()
        if (cleanedBytes.isEmpty()) {
            return CaptureResult(null, speechActive = speechActive, speechJustStarted = false, speechJustEnded = false)
        }

        val justStarted = !wasSpeechActive && speechActive
        val justEnded = wasSpeechActive && !speechActive

        return if (speechActive) {
            passedChunks.incrementAndGet()
            val payload = if (justStarted && preRollSize > 0) {
                val combined = ByteArray(preRollSize + cleanedBytes.size)
                val copied = drainPreRoll(combined)
                cleanedBytes.copyInto(combined, destinationOffset = copied)
                combined
            } else {
                cleanedBytes
            }
            CaptureResult(
                pcm16kToSend = payload,
                speechActive = true,
                speechJustStarted = justStarted,
                speechJustEnded = false,
            )
        } else {
            appendPreRoll(cleanedBytes)
            suppressedChunks.incrementAndGet()
            CaptureResult(
                pcm16kToSend = if (emitSilenceWhenIdle) ByteArray(cleanedBytes.size) else null,
                speechActive = false,
                speechJustStarted = false,
                speechJustEnded = justEnded,
            )
        }
    }

    private fun processCaptureFrame160(headset: Boolean): FloatArray {
        val ec = echoControl
        val cBuf = captureBuffer
        if (headset || ec == null || cBuf == null) {
            return captureFrame160.copyOf()
        }
        return synchronized(aecLock) {
            if (closed.get() || echoControl == null) return@synchronized captureFrame160.copyOf()
            cBuf.writeChannel(0, captureFrame160)
            ec.analyzeCapture(cBuf)
            ec.processCapture(cBuf, false)
            captureFramesProcessed.incrementAndGet()
            cBuf.readChannel(0)
        }
    }

    private fun feedVadAndUpdateState(
        samples160: FloatArray,
        frameRms: Float,
        playbackActive: Boolean,
        headset: Boolean,
        nowMs: Long,
    ) {
        val vad = sileroVad
        if (vad == null) {
            // Fallback when ONNX VAD is unavailable: allow on headset or when RMS clears speaker gate
            val threshold = if (!headset && playbackActive) FALLBACK_BARGE_IN_RMS else FALLBACK_IDLE_RMS
            if (frameRms >= threshold) {
                consecutiveSpeechWindows++
                val needed = if (!headset && playbackActive) 6 else 2
                if (consecutiveSpeechWindows >= needed) {
                    speechActive = true
                    lastSpeechDetectedAtMs = nowMs
                }
            } else {
                consecutiveSpeechWindows = 0
                if (speechActive && nowMs - lastSpeechDetectedAtMs >= SPEECH_HANGOVER_MS) {
                    speechActive = false
                }
            }
            return
        }

        for (i in samples160.indices) {
            vadWindow[vadWindowFill++] = (samples160[i] / 32768f).coerceIn(-1f, 1f)
            if (vadWindowFill == SileroVadEngine.WINDOW_SAMPLES) {
                vadWindowFill = 0
                val prob = runCatching { vad.predict(vadWindow) }.getOrDefault(0f)
                val speakerBargeIn = !headset && playbackActive
                val startThreshold = if (speakerBargeIn) VAD_BARGE_IN_THRESHOLD else VAD_IDLE_THRESHOLD
                val requiredWindows = if (speakerBargeIn) VAD_BARGE_IN_CONFIRM_WINDOWS else VAD_IDLE_CONFIRM_WINDOWS
                val rmsOk = !speakerBargeIn || frameRms >= BARGE_IN_MIN_POST_AEC_RMS

                if (speechActive) {
                    if (prob >= VAD_KEEP_THRESHOLD && (!speakerBargeIn || frameRms >= BARGE_IN_KEEP_RMS)) {
                        lastSpeechDetectedAtMs = nowMs
                    } else if (nowMs - lastSpeechDetectedAtMs >= SPEECH_HANGOVER_MS) {
                        speechActive = false
                        consecutiveSpeechWindows = 0
                    }
                } else {
                    if (prob >= startThreshold && rmsOk) {
                        consecutiveSpeechWindows++
                        if (consecutiveSpeechWindows >= requiredWindows) {
                            speechActive = true
                            lastSpeechDetectedAtMs = nowMs
                        }
                    } else {
                        consecutiveSpeechWindows = 0
                    }
                }
            }
        }
    }

    private fun appendPreRoll(data: ByteArray) {
        if (data.isEmpty()) return
        val capacity = preRollBuffer.size
        if (data.size >= capacity) {
            data.copyInto(preRollBuffer, 0, data.size - capacity, data.size)
            preRollHead = 0
            preRollSize = capacity
            return
        }
        val overflow = preRollSize + data.size - capacity
        if (overflow > 0) {
            preRollHead = (preRollHead + overflow) % capacity
            preRollSize -= overflow
        }
        val tail = (preRollHead + preRollSize) % capacity
        val first = minOf(data.size, capacity - tail)
        data.copyInto(preRollBuffer, tail, 0, first)
        if (first < data.size) {
            data.copyInto(preRollBuffer, 0, first, data.size)
        }
        preRollSize += data.size
    }

    private fun drainPreRoll(dest: ByteArray): Int {
        val count = preRollSize
        if (count <= 0) return 0
        val capacity = preRollBuffer.size
        val first = minOf(count, capacity - preRollHead)
        preRollBuffer.copyInto(dest, 0, preRollHead, preRollHead + first)
        if (first < count) {
            preRollBuffer.copyInto(dest, first, 0, count - first)
        }
        preRollHead = 0
        preRollSize = 0
        return count
    }

    private fun queryExternalOutputConnected(): Boolean {
        val manager = audioManager ?: return false
        val outputs = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return false
        return outputs.any { device ->
            when (device.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_USB_HEADSET -> true
                else -> (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    device.type == AudioDeviceInfo.TYPE_HEARING_AID) ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        device.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
        }
    }

    fun logSummary() {
        val aec3Ready = echoControl != null
        val vadReady = sileroVad != null
        val metrics = synchronized(aecLock) {
            runCatching { echoControl?.getMetrics() }.getOrNull()
        }
        logger?.log(
            2,
            tag,
            "FULL_DUPLEX_STATS mode=${mode.name.lowercase()} aec3=$aec3Ready sileroVad=$vadReady headset=$cachedHeadsetConnected " +
                "renderFrames=${renderFramesFed.get()} captureFrames=${captureFramesProcessed.get()} " +
                "passed=${passedChunks.get()} suppressed=${suppressedChunks.get()} " +
                "erl=${metrics?.echoReturnLoss?.roundToInt() ?: 0} erle=${metrics?.echoReturnLossEnhancement?.roundToInt() ?: 0} " +
                "delayMs=${metrics?.delayMs ?: 0}",
        )
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        logSummary()
        runCatching { sileroVad?.close() }
        sileroVad = null
        synchronized(aecLock) {
            releaseAec3Locked()
        }
    }

    private fun releaseAec3Locked() {
        runCatching { renderBuffer?.close() }
        runCatching { captureBuffer?.close() }
        runCatching { echoControl?.close() }
        runCatching { aecFactory?.close() }
        runCatching { aecEnv?.close() }
        runCatching { aecConfig?.close() }
        renderBuffer = null
        captureBuffer = null
        echoControl = null
        aecFactory = null
        aecEnv = null
        aecConfig = null
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val AEC3_FRAME_SAMPLES = 160 // 10 ms @ 16 kHz
        private const val DEFAULT_DELAY_BLOCKS = 25 // ~100 ms initial delay hint
        private const val MAX_AEC_DELAY_MS = 350
        private const val PLAYBACK_TAIL_MS = 380L
        private const val ROUTE_CHECK_INTERVAL_MS = 1_500L
        private const val PRE_ROLL_BYTES = 8_000 // 250 ms @ 16 kHz 16-bit mono

        private const val VAD_IDLE_THRESHOLD = 0.45f
        private const val VAD_BARGE_IN_THRESHOLD = 0.68f
        private const val VAD_KEEP_THRESHOLD = 0.35f
        private const val VAD_IDLE_CONFIRM_WINDOWS = 2 // ~64 ms
        private const val VAD_BARGE_IN_CONFIRM_WINDOWS = 4 // ~128 ms
        private const val SPEECH_HANGOVER_MS = 500L
        private const val BARGE_IN_MIN_POST_AEC_RMS = 300f
        private const val BARGE_IN_KEEP_RMS = 160f
        private const val FALLBACK_IDLE_RMS = 180f
        private const val FALLBACK_BARGE_IN_RMS = 900f

        private fun hasAudibleSignal(data: ByteArray, offset: Int, length: Int): Boolean {
            val end = offset + length
            var i = offset + 1
            while (i < end) {
                val hi = data[i].toInt()
                if (hi !in -1..0) return true
                i += 4
            }
            return false
        }

        private fun computeRms(samples: FloatArray): Float {
            var sumSq = 0.0
            for (v in samples) sumSq += v.toDouble() * v.toDouble()
            return sqrt(sumSq / samples.size).toFloat()
        }

        private fun appendFloatsAsPcm16(samples: FloatArray, out: ByteArrayOutputStream) {
            for (v in samples) {
                val s = v.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out.write(s and 0xFF)
                out.write((s shr 8) and 0xFF)
            }
        }
    }
}
