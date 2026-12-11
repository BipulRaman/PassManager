package `in`.bipul.passman.otp

import android.graphics.Bitmap
import androidx.core.graphics.scale
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** Reads QR codes, from camera frames and from pictures, with ZXing (offline). */
object QrCodes {
    private val fast = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
    private val thorough = fast + (DecodeHintType.TRY_HARDER to true)

    /** The text of a QR code in a camera frame's luminance (Y) plane, if there's one. */
    fun decode(luminance: ByteArray, rowStride: Int, width: Int, height: Int): String? =
        read(PlanarYUVLuminanceSource(luminance, rowStride, height, 0, 0, width, height, false), fast)

    /** The text of a QR code in a picture (a screenshot of a 2FA setup page, say). */
    fun decode(picture: Bitmap): String? {
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(picture.width, picture.height))
        val bitmap = if (scale < 1f) picture.scale((picture.width * scale).toInt(), (picture.height * scale).toInt()) else picture
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
        return read(source, thorough) ?: read(source.invert(), thorough)
    }

    private fun read(source: LuminanceSource, hints: Map<DecodeHintType, Any>): String? {
        for (bitmap in listOf(BinaryBitmap(HybridBinarizer(source)), BinaryBitmap(GlobalHistogramBinarizer(source)))) {
            try {
                return QRCodeReader().decode(bitmap, hints).text
            } catch (e: NotFoundException) {
                // Try the other binarizer.
            } catch (e: ReaderException) {
                // Damaged or partial code: try the other binarizer.
            }
        }
        return null
    }

    private const val MAX_SIDE = 1600
}
