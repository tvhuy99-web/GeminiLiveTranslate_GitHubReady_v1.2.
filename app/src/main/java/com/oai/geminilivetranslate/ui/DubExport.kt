@file:Suppress("DEPRECATION")

package com.oai.geminilivetranslate.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SpeedChangingAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.CanvasOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.oai.geminilivetranslate.audio.DubMixer
import com.oai.geminilivetranslate.audio.MediaFormatPlan
import com.oai.geminilivetranslate.audio.TtsSelection
import com.oai.geminilivetranslate.audio.RobustTtsEngine
import com.oai.geminilivetranslate.core.SubtitleStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

internal fun duckTimeMs(text: String, speed: Float) =
    ((text.length * 65L) / speed).toLong().coerceIn(500L, 8_000L) + 300L

internal data class DubOptions(
    val format: MediaFormatPlan,
    val reader: TtsSelection,
    val speed: Float,
    val original: Float,
    val ducked: Float,
    val voice: Float,
    val queue: Boolean,
    val captions: Boolean,
)

@androidx.annotation.OptIn(UnstableApi::class)
internal class DubExport(private val options: DubOptions) {
    private val clips = mutableListOf<DubMixer.Clip>()

    suspend fun render(
        context: Context, uri: Uri, cues: List<SubtitleStore.Cue>, engine: RobustTtsEngine,
        work: File, output: File, progress: (Int) -> Unit,
    ) {
        val duration = withContext(Dispatchers.IO) {
            val meta = MediaMetadataRetriever()
            try {
                runCatching {
                    meta.setDataSource(context, uri)
                    meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                }.getOrNull()?.takeIf { it > 0L } ?: Long.MAX_VALUE
            } finally {
                meta.release()
            }
        }
        val active = cues.filter { it.startMs < duration && it.text.any { ch -> ch.isLetterOrDigit() } }.sortedBy { it.startMs }
        check(active.isNotEmpty()) { "Phụ đề nằm ngoài video" }
        active.forEachIndexed { index, cue ->
            val wav = File(work, "$index.wav")
            engine.renderSpeech(cue.text, options.reader.rate, options.reader.pitch, wav)
            clips.add(DubMixer.Clip(
                (cue.startMs * 1000.0 / options.speed).toLong(),
                duckTimeMs(cue.text, options.reader.rate) * 1000L, wav,
            ))
            progress(50 * (index + 1) / active.size)
        }

        val original = OriginalFormatExport(options.format)
        if (!options.format.video || (!options.captions && options.speed == 1f)) {
            original.mix(context, uri, output, work, options, clips, progress)
            return
        }
        val rendered = if (options.format == MediaFormatPlan.MP4) output else File(work, "rendered.mp4")
        val audio = mutableListOf<AudioProcessor>()
        val video = mutableListOf<Effect>()
        if (options.captions) {
            val overlay = object : CanvasOverlay(true) {
                private val painter = CaptionPainter()
                override fun onDraw(canvas: Canvas, presentationTimeUs: Long) {
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                    val cue = active.getOrNull(active.indexAt(presentationTimeUs / 1000L))
                    if (cue != null) painter.draw(canvas, cue.text)
                }
            }
            video.add(OverlayEffect(listOf(overlay)))
        }
        if (options.speed != 1f) {
            val speedProvider = object : SpeedProvider {
                override fun getSpeed(timeUs: Long) = options.speed
                override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
            }
            audio.add(SpeedChangingAudioProcessor(speedProvider))
            video.add(SpeedChangeEffect(options.speed))
        }
        audio.add(MixProcessor())
        val item = EditedMediaItem.Builder(MediaItem.fromUri(uri))
            .setEffects(Effects(audio, video)).build()
        val done = CompletableDeferred<Unit>()
        val transformer = Transformer.Builder(context)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    done.complete(Unit)
                }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    done.completeExceptionally(exportException)
                }
            }).build()
        try {
            transformer.start(item, rendered.absolutePath)
            val state = ProgressHolder()
            while (!done.isCompleted) {
                delay(300)
                if (!done.isCompleted && transformer.getProgress(state) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    progress(50 + state.progress * 49 / 100)
                }
            }
            done.await()
            if (rendered != output) original.repackage(rendered, output)
        } finally {
            if (!done.isCompleted) transformer.cancel()
        }
    }

    private inner class MixProcessor : BaseAudioProcessor() {
        private lateinit var mixer: DubMixer
        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
                throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
            }
            return inputAudioFormat
        }

        override fun onFlush() {
            mixer = DubMixer(clips, options.original, options.ducked, options.voice, options.queue, inputAudioFormat.sampleRate, true)
        }

        override fun queueInput(inputBuffer: ByteBuffer) {
            val output = replaceOutputBuffer(inputBuffer.remaining())
            mixer.mix(inputBuffer, output, inputAudioFormat.channelCount)
            output.flip()
        }
    }
}
