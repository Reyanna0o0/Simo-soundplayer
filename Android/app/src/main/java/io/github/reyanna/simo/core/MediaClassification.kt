package io.github.reyanna.simo.core

/** Import, relink selection and database validation must agree on attachment kinds. */
object MediaClassification {
    val videoTypes = setOf("mp4", "m4v", "mkv", "webm", "avi", "mov", "mpg", "mpeg", "m2ts", "mts", "3gp", "3g2", "flv", "wmv", "ogv", "rmvb", "vob", "ts")
    val audioTypes = setOf("mp3", "m4a", "m4b", "aac", "wav", "wave", "aiff", "aif", "flac", "caf", "ogg", "oga", "opus", "wma", "amr", "ape", "wv", "mid", "midi", "mka", "tak", "tta")
    val mediaTypes = audioTypes + videoTypes
    val imageTypes = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "tiff", "tif", "heic", "heif", "avif", "ico")
    val subtitleTypes = setOf("srt", "vtt", "webvtt", "lrc", "ass", "ssa", "smi", "sami")
    val documentTypes = setOf("md", "markdown", "html", "htm", "epub", "rtf", "doc", "docx", "mobi")
    val attachmentTypes = imageTypes + setOf("pdf", "txt") + documentTypes + subtitleTypes
    fun attachmentKind(type: String): String = when (type.lowercase()) {
        "pdf" -> "pdf"
        "txt" -> "text"
        in imageTypes -> "image"
        in videoTypes -> "video"
        in documentTypes -> "document"
        else -> "other"
    }
}
