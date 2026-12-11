package `in`.bipul.passman.ui.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import `in`.bipul.passman.otp.OtpSecret
import `in`.bipul.passman.otp.Totp
import `in`.bipul.passman.ui.theme.Depth
import kotlinx.coroutines.delay
import java.io.IOException

/** The clock, ticking once a second while shown (for 2FA codes). */
@Composable
fun rememberTicker(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000 - now % 1000)
        }
    }
    return now
}

/** "123 456": a code in two halves, easier to read out and type. */
fun spaced(code: String): String = if (code.length >= 6) code.substring(0, code.length / 2) + " " + code.substring(code.length / 2) else code

/** The current 2FA code, large, with a ring showing how long it has left. */
@Composable
fun TotpCode(secret: OtpSecret, now: Long, modifier: Modifier = Modifier) {
    val code = remember(secret, now / 1000 / secret.period) { Totp.code(secret, now) }
    val left = Totp.secondsLeft(secret, now)
    val color = if (left <= 5) Depth.Danger else MaterialTheme.colorScheme.primary
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(spaced(code), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, color = color)
        Spacer(Modifier.width(12.dp))
        CountdownRing(left, secret.period)
    }
}

@Composable
fun CountdownRing(left: Int, period: Int) {
    val color = if (left <= 5) Depth.Danger else MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceVariant
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(28.dp)) {
            val stroke = 3.dp.toPx()
            val inset = stroke / 2
            drawArc(track, 0f, 360f, false, topLeft = Offset(inset, inset), size = Size(size.width - stroke, size.height - stroke), style = Stroke(stroke))
            drawArc(
                color, -90f, 360f * left / period, false,
                topLeft = Offset(inset, inset), size = Size(size.width - stroke, size.height - stroke),
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
        }
        Text(left.toString(), style = MaterialTheme.typography.labelSmall, color = color)
    }
}

/** A picture from the photo picker, upright and small enough to scan for a QR code. */
internal fun decodeQrPicture(context: Context, uri: Uri): Bitmap? = try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val side = maxOf(info.size.width, info.size.height)
            if (side > 2400) decoder.setTargetSampleSize(side / 1600)
        }
    } else {
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
    }
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
} catch (_: OutOfMemoryError) {
    null
}
