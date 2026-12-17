package com.oai.geminilivetranslate.audio

/** The suffix comes from the source, never from the temporary transcription file. */
internal enum class MediaFormatPlan(
    val mime: String,
    val encoder: String,
    val video: Boolean = false,
) {
    MP4("video/mp4", "aac", true),
    M4V("video/x-m4v", "aac", true),
    MOV("video/quicktime", "aac", true),
    MKV("video/x-matroska", "aac", true),
    WEBM("video/webm", "libopus", true),
    AVI("video/x-msvideo", "libmp3lame", true),
    FLV("video/x-flv", "aac", true),
    TS("video/mp2t", "aac", true),
    MP3("audio/mpeg", "libmp3lame"),
    M4A("audio/mp4", "aac"),
    AAC("audio/aac", "aac"),
    WAV("audio/wav", "pcm_s16le"),
    FLAC("audio/flac", "flac"),
    OGG("audio/ogg", "libvorbis"),
    OPUS("audio/opus", "libopus"),
    MKA("audio/x-matroska", "flac");

    val audioArgs: List<String> get() = when (encoder) {
        "flac", "pcm_s16le" -> listOf("-c:a", encoder)
        else -> listOf("-c:a", encoder, "-b:a", "192k")
    }

    companion object {
        fun fromName(name: String): MediaFormatPlan? {
            val ext = name.substringAfterLast('.', "")
            return entries.firstOrNull { it.name.equals(ext, ignoreCase = true) }
        }
    }
}
