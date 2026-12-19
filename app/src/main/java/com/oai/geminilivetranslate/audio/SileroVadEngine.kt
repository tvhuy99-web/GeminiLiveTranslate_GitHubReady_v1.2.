package com.oai.geminilivetranslate.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.oai.geminilivetranslate.core.SessionLogger
import java.nio.FloatBuffer
import java.nio.LongBuffer

internal class SileroVadEngine private constructor(
    private val environment: OrtEnvironment,
    private val session: OrtSession,
) : AutoCloseable {
    private val contextWindow = FloatArray(CONTEXT_SAMPLES)
    private val state = FloatArray(STATE_SIZE)
    private val modelInput = FloatArray(CONTEXT_SAMPLES + WINDOW_SAMPLES)
    private val sampleRateInput = longArrayOf(SAMPLE_RATE.toLong())
    @Volatile private var closed = false

    @Synchronized
    fun predict(samples512Normalized: FloatArray): Float {
        if (closed) return 0f
        require(samples512Normalized.size == WINDOW_SAMPLES) {
            "Silero VAD yêu cầu đúng $WINDOW_SAMPLES mẫu ở 16kHz"
        }
        contextWindow.copyInto(modelInput, destinationOffset = 0)
        samples512Normalized.copyInto(modelInput, destinationOffset = CONTEXT_SAMPLES)

        return OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(modelInput),
            longArrayOf(1L, modelInput.size.toLong()),
        ).use { audioTensor ->
            OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(state),
                longArrayOf(2L, 1L, 128L),
            ).use { stateTensor ->
                OnnxTensor.createTensor(
                    environment,
                    LongBuffer.wrap(sampleRateInput),
                    longArrayOf(),
                ).use { rateTensor ->
                    session.run(
                        mapOf(
                            "input" to audioTensor,
                            "state" to stateTensor,
                            "sr" to rateTensor,
                        ),
                    ).use { result ->
                        val prob = (result[0] as OnnxTensor).floatBuffer.get(0)
                        (result[1] as OnnxTensor).floatBuffer.get(state)
                        samples512Normalized.copyInto(
                            destination = contextWindow,
                            destinationOffset = 0,
                            startIndex = WINDOW_SAMPLES - CONTEXT_SAMPLES,
                            endIndex = WINDOW_SAMPLES,
                        )
                        prob
                    }
                }
            }
        }
    }

    @Synchronized
    fun reset() {
        contextWindow.fill(0f)
        state.fill(0f)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { session.close() }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val WINDOW_SAMPLES = 512
        private const val CONTEXT_SAMPLES = 64
        private const val STATE_SIZE = 2 * 1 * 128
        private const val ASSET_NAME = "silero_vad.onnx"

        fun createOrNull(context: Context, logger: SessionLogger?, tag: String): SileroVadEngine? {
            return runCatching {
                val modelBytes = context.assets.open(ASSET_NAME).use { it.readBytes() }
                val env = OrtEnvironment.getEnvironment()
                val session = OrtSession.SessionOptions().use { options ->
                    options.setIntraOpNumThreads(1)
                    options.setInterOpNumThreads(1)
                    env.createSession(modelBytes, options)
                }
                SileroVadEngine(env, session)
            }.onFailure { error ->
                logger?.log(1, tag, "Không nạp được Silero VAD ONNX; chuyển sang cổng năng lượng dự phòng", error)
            }.getOrNull()
        }
    }
}
