package com.oai.geminilivetranslate.ui

import android.content.Context
import android.net.Uri
import com.oai.geminilivetranslate.audio.DubMixer
import com.oai.geminilivetranslate.audio.MediaConversion
import com.oai.geminilivetranslate.audio.MediaFormatPlan
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class OriginalFormatExport(private val format: MediaFormatPlan) {
    private val failure = "Không thể xuất đúng định dạng ${format.name} trên thiết bị này"

    // Only the Media3 path with visual effects needs an intermediate video.
    suspend fun repackage(rendered: File, output: File) {
        val video = if (format == MediaFormatPlan.WEBM) {
            listOf("-c:v", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "6", "-crf", "28", "-b:v", "0")
        } else listOf("-c:v", "copy")
        val audio = if (format.encoder == "aac") listOf("-c:a", "copy") else format.audioArgs
        MediaConversion.run(listOf("-i", rendered.path, "-map", "0:v:0", "-map", "0:a:0") +
            video + audio + output.path, failure)
    }

    suspend fun mix(
        context: Context, uri: Uri, output: File, work: File, options: DubOptions,
        clips: List<DubMixer.Clip>, progress: (Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val pcm = File(work, "mix.pcm")
        val raw = listOf("-f", "s16le", "-ar", "48000", "-ac", "2")
        val filters = mutableListOf("aresample=48000:async=1:first_pts=0")
        if (options.speed > 2f) {
            filters += "atempo=2"
            filters += "atempo=${options.speed / 2}"
        } else if (options.speed != 1f) filters += "atempo=${options.speed}"
        MediaConversion.run(MediaConversion.input(context, uri) +
            listOf("-map", "0:a:0", "-af", filters.joinToString(",")) + raw + pcm.path,
            "Không giải mã được âm thanh gốc")
        val mixer = DubMixer(clips, options.original, options.ducked, options.voice, options.queue, 48000)
        // Rewrite aligned stereo blocks in place. Never keep the full soundtrack in RAM.
        RandomAccessFile(pcm, "rw").use { file ->
            val size = file.length()
            check(size > 0 && size % 4L == 0L) { "Âm thanh gốc không hợp lệ" }
            val input = ByteBuffer.allocate(262144).order(ByteOrder.LITTLE_ENDIAN)
            val mixed = ByteBuffer.allocate(input.capacity()).order(ByteOrder.LITTLE_ENDIAN)
            var last = 50
            while (file.filePointer < size) {
                currentCoroutineContext().ensureActive()
                val offset = file.filePointer
                val count = minOf(input.capacity().toLong(), size - offset).toInt()
                file.readFully(input.array(), 0, count)
                input.clear()
                input.limit(count)
                mixed.clear()
                mixer.mix(input, mixed, 2)
                file.seek(offset)
                file.write(mixed.array(), 0, count)
                val percent = 60 + (file.filePointer * 25 / size).toInt()
                if (percent != last) withContext(Dispatchers.Main) { progress(percent) }
                last = percent
            }
        }
        val source = if (format.video) MediaConversion.input(context, uri) else emptyList()
        val mapping = if (format.video) {
            listOf("-map", "0:V:0", "-map", "1:a:0", "-c:v", "copy")
        } else listOf("-map", "0:a:0")
        MediaConversion.run(source + raw + listOf("-i", pcm.path) + mapping + format.audioArgs + output.path, failure)
    }
}
