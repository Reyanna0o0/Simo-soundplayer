package io.github.reyanna.simo.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiHostAttachmentImageAndRtfTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private fun bitmap(format: Bitmap.CompressFormat): ByteArray = ByteArrayOutputStream().also { stream ->
        Bitmap.createBitmap(2, 3, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLUE); compress(format, 90, stream); recycle() }
    }.toByteArray()
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    @Test fun pngAndJpegRtfPicturesKeepBytesInOfflineImageElements() {
        for ((format, word, mime) in listOf(Triple(Bitmap.CompressFormat.PNG, "pngblip", "png"), Triple(Bitmap.CompressFormat.JPEG, "jpegblip", "jpeg"))) {
            val bytes = bitmap(format)
            val input = "{\\rtf1 Before{\\pict\\$word\\picwgoal300\\pichgoal450 ${hex(bytes)}}After}"
            val result = RtfDocument.read(input.toByteArray(Charsets.ISO_8859_1))
            assertTrue(result.warnings.toString(), result.warnings.isEmpty())
            assertTrue(result.html.contains("data:image/$mime;base64,${java.util.Base64.getEncoder().encodeToString(bytes)}"))
            assertTrue(result.html.indexOf("Before") < result.html.indexOf("<img")); assertTrue(result.html.indexOf("<img") < result.html.indexOf("After"))
            assertTrue(result.html.contains("width=\"20\" height=\"30\""))
        }
    }
    @Test fun binaryPngAndShapePictureWrapperAreParsedWithoutTreatingBytesAsRtfControls() {
        val bytes = bitmap(Bitmap.CompressFormat.PNG)
        val input = "{\\rtf1 {\\*\\shppict{\\pict\\pngblip\\bin${bytes.size} " + bytes.toString(Charsets.ISO_8859_1) + "}}End}"
        val result = RtfDocument.read(input.toByteArray(Charsets.ISO_8859_1))
        assertTrue(result.warnings.isEmpty()); assertTrue(result.html.contains("data:image/png;base64,")); assertTrue(result.html.endsWith("End</div>"))
    }
    @Test fun officeObjectsWindowsPicturesAndBrokenImagesHaveExplicitWarningsAndNoExecutableContent() {
        val input = "{\\rtf1 Before{\\object{\\*\\objdata 010203}{\\result secret-object}}{\\pict\\wmetafile8 0102}{\\pict\\pngblip BAD}After}"
        val result = RtfDocument.read(input.toByteArray())
        assertEquals(setOf(RtfDocument.specialContentWarning, RtfDocument.unreadablePictureWarning), result.warnings.toSet())
        assertFalse(result.html.contains("secret-object")); assertFalse(result.html.contains("<img")); assertFalse(result.html.contains("010203"))
        assertTrue(result.html.contains("BeforeAfter"))
        assertTrue(runCatching { RtfDocument.read("{\\rtf1{\\pict\\pngblip\\bin99 x}}".toByteArray()) }.isFailure)
    }
    @Test fun rtfLoaderCarriesSpecialContentWarningAndPreservesOriginalFile() = runBlocking<Unit> {
        val file = File.createTempFile("rtf-special", ".rtf", context.cacheDir)
        val original = "{\\rtf1 Text{\\object{\\*\\objdata 010203}}}".toByteArray()
        try {
            file.writeBytes(original)
            val document = AttachmentDocuments.load(context, Uri.fromFile(file), "rtf")
            assertEquals(listOf(RtfDocument.specialContentWarning), document.warnings)
            assertArrayEquals(original, file.readBytes()); assertTrue(document.resources.getValue("index.html").toString(Charsets.UTF_8).contains("Text"))
        } finally { file.delete() }
    }
    @Test fun imageDecoderReadsPngAndAnimatedGifAsRealDrawablesAndRejectsBrokenFiles() = runBlocking<Unit> {
        val png = File.createTempFile("attachment", ".png", context.cacheDir)
        val gif = File.createTempFile("attachment", ".gif", context.cacheDir)
        val broken = File.createTempFile("attachment", ".tiff", context.cacheDir)
        try {
            png.writeBytes(bitmap(Bitmap.CompressFormat.PNG))
            val image = loadAttachmentImage(context, Uri.fromFile(png)); assertEquals(2, image.intrinsicWidth); assertEquals(3, image.intrinsicHeight)
            val bytes = ByteArrayOutputStream()
            bytes.write("GIF89a".toByteArray()); bytes.write(byteArrayOf(1, 0, 1, 0, 0x80.toByte(), 0, 0, 0, 0, 0, -1, -1, -1))
            bytes.write(byteArrayOf(0x21, 0xff.toByte(), 11)); bytes.write("NETSCAPE2.0".toByteArray()); bytes.write(byteArrayOf(3, 1, 0, 0, 0))
            repeat(2) { frame ->
                bytes.write(byteArrayOf(0x21, 0xf9.toByte(), 4, 0, 10, 0, 0, 0))
                bytes.write(byteArrayOf(0x2c, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, (if (frame == 0) 0x44 else 0x4c).toByte(), 1, 0))
            }
            bytes.write(0x3b); gif.writeBytes(bytes.toByteArray())
            val animation = loadAttachmentImage(context, Uri.fromFile(gif))
            assertTrue(animation is AnimatedImageDrawable)
            (animation as AnimatedImageDrawable).start(); assertTrue(animation.isRunning); animation.stop(); assertFalse(animation.isRunning)
            broken.writeText("not an image")
            assertTrue(runCatching { loadAttachmentImage(context, Uri.fromFile(broken)) }.isFailure)
        } finally { png.delete(); gif.delete(); broken.delete() }
    }
}
