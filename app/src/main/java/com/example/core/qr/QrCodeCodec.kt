package com.example.core.qr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Pure ZXing-backed QR encoder and decoder for Bitmaps, Photo Picker [Uri]s, and CameraX YUV frames,
 * plus safe PNG file export helpers.
 */
object QrCodeCodec {

    private const val MAX_IMAGE_DIM_PX = 1600

    fun encodeQrBitmap(content: String, sizePx: Int = 720): Result<Bitmap> = runCatching {
        val text = content.trim()
        require(text.isNotEmpty()) { "QR content is empty" }
        val clampedSize = sizePx.coerceIn(200, 1280)
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 2
        )
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, clampedSize, clampedSize, hints)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val offset = y * width
            for (x in 0 until width) {
                pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    fun decodeQrFromBitmap(bitmap: Bitmap): Result<String> = runCatching {
        val width = bitmap.width
        val height = bitmap.height
        require(width > 0 && height > 0) { "Empty bitmap" }

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val source = RGBLuminanceSource(width, height, pixels)
        val reader = createQrReader()

        val normalResult = runCatching {
            reader.decode(BinaryBitmap(HybridBinarizer(source)))
        }.getOrNull()
        if (normalResult != null && normalResult.text.isNotBlank()) {
            return@runCatching normalResult.text
        }

        // Fallback for light-on-dark QR codes
        reader.reset()
        val invertedResult = runCatching {
            reader.decode(BinaryBitmap(HybridBinarizer(source.invert())))
        }.getOrNull()
        invertedResult?.text?.takeIf { it.isNotBlank() }
            ?: error("No QR code detected in image")
    }

    suspend fun decodeQrFromUri(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            } ?: error("Cannot open selected image")

            var sampleSize = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sampleSize > MAX_IMAGE_DIM_PX) {
                sampleSize *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            } ?: error("Failed to decode selected image")

            try {
                decodeQrFromBitmap(bitmap).getOrThrow()
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
    }

    fun decodeQrFromYuvPlanes(
        yBytes: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int
    ): String? {
        if (width <= 0 || height <= 0) return null
        val normalizedY = if (rowStride == width && yBytes.size >= width * height) {
            yBytes
        } else {
            val out = ByteArray(width * height)
            for (row in 0 until height) {
                val srcOffset = row * rowStride
                if (srcOffset + width <= yBytes.size) {
                    System.arraycopy(yBytes, srcOffset, out, row * width, width)
                }
            }
            out
        }

        val source = PlanarYUVLuminanceSource(
            normalizedY,
            width,
            height,
            0,
            0,
            width,
            height,
            false
        )
        val reader = createQrReader()
        val normal = runCatching {
            reader.decode(BinaryBitmap(HybridBinarizer(source)))
        }.getOrNull()?.text
        if (!normal.isNullOrBlank()) return normal

        reader.reset()
        return runCatching {
            reader.decode(BinaryBitmap(HybridBinarizer(source.invert())))
        }.getOrNull()?.text?.takeIf { it.isNotBlank() }
    }

    suspend fun writeQrPngToCacheForShare(
        context: Context,
        bitmap: Bitmap,
        fileName: String
    ): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "qr_exports").apply { mkdirs() }
            val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                .ifBlank { "proxypulse_qr.png" }
                .let { if (it.endsWith(".png", ignoreCase = true)) it else "$it.png" }
            val outFile = File(dir, safeName)
            FileOutputStream(outFile).use { fos ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                    "PNG compression failed"
                }
            }
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )
        }
    }

    suspend fun writeQrPngToUri(
        context: Context,
        bitmap: Bitmap,
        destinationUri: Uri
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openOutputStream(destinationUri)?.use { os ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, os)) {
                    "PNG write failed"
                }
            } ?: error("Unable to open output stream")
            Unit
        }
    }

    private fun createQrReader(): MultiFormatReader {
        return MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                    DecodeHintType.TRY_HARDER to true,
                    DecodeHintType.CHARACTER_SET to "UTF-8"
                )
            )
        }
    }
}
