package com.oai.geminilivetranslate.audio

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

internal object MediaConversion {
    fun input(context: Context, uri: Uri): List<String> {
        val source = FFmpegKitConfig.getSafParameterForRead(context, uri)
        return listOf("-protocol_whitelist", "saf", "-i", source)
    }

    // Let the native writer close its files before deleting this job's workspace.
    suspend fun run(args: List<String>, failure: String) {
        currentCoroutineContext().ensureActive()
        val finished = CompletableDeferred<Boolean>()
        val session = FFmpegKit.executeWithArgumentsAsync(
            (listOf("-nostdin", "-hide_banner", "-loglevel", "error", "-y") + args).toTypedArray(),
            { completed -> finished.complete(ReturnCode.isSuccess(completed.returnCode)) },
        )
        try {
            check(finished.await()) { failure }
        } catch (cancelled: CancellationException) {
            FFmpegKit.cancel(session.sessionId)
            withContext(NonCancellable) { finished.await() }
            throw cancelled
        }
    }

    suspend fun forTranscription(context: Context, uri: Uri, work: File, maxMs: Long): File =
        withContext(Dispatchers.IO) {
            val wav = File(work, "speech.wav")
            run(input(context, uri) + listOf(
                "-map", "0:a:0", "-vn", "-sn", "-dn", "-map_metadata", "-1",
                "-af", "aresample=16000:async=1:first_pts=0", "-ac", "1", "-ar", "16000",
                "-t", (maxMs / 1000 + 1).toString(), "-c:a", "pcm_s16le", wav.path,
            ), "Không chuyển được âm thanh. Hãy kiểm tra tệp nguồn")
            check(wav.length() > 80) { "Không có âm thanh để chép lời" }
            wav
        }
}
