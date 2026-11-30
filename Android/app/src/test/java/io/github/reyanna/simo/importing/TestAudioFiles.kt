package io.github.reyanna.simo.importing

import io.github.reyanna.simo.mediaexport.PcmFormat
import io.github.reyanna.simo.mediaexport.WavWriter
import java.io.File

internal object TestAudioFiles {
    /** Ten seconds of real mono PCM. Import tests exercise readable frames without playing any sound. */
    fun wave(file: File): File = file.apply {
        parentFile?.mkdirs()
        WavWriter(this, PcmFormat(8000, 1)).use { it.write(ByteArray(160_000)) }
    }
}
