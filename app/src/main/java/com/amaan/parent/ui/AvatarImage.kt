package com.amaan.parent.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.amaan.parent.data.AvatarLogic
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * A round profile picture. When there is a cached file it is drawn; otherwise the initials stand in,
 * so a card never shows an empty circle while a picture is still on its way.
 */
@Composable
fun AvatarImage(
    path: String?,
    initials: String,
    size: Dp,
    background: Color = DesignColors.Navy,
    textColor: Color = Color.White,
    modifier: Modifier = Modifier
) {
    val bitmap = remember(path) {
        path?.let { p -> runCatching { BitmapFactory.decodeFile(File(p).absolutePath) }.getOrNull() }
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(background),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = initials,
                color = textColor,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.36f).sp
            )
        }
    }
}

/**
 * Opens the phone's own picture picker and hands back a JPEG that fits the relay: 512 on the long
 * edge, quality 85, under 150 KB. The picker gives a temporary read grant, so the app needs no
 * access to the photo library at all — and it never sees the rest of the gallery.
 */
@Composable
fun rememberAvatarPicker(onPicked: (ByteArray) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull() ?: return@rememberLauncherForActivityResult
        val jpeg = downscaleToJpeg(bytes) ?: return@rememberLauncherForActivityResult
        onPicked(jpeg)
    }
    return {
        launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
}

/** Re-encodes any picked image into the one shape the relay accepts, or null if it cannot. */
fun downscaleToJpeg(source: ByteArray): ByteArray? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(source, 0, source.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    // Decode at the smallest power-of-two sample that is still bigger than the target, so a 12 MP
    // camera photo never sits in memory at full size just to be shrunk.
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= AvatarLogic.MAX_EDGE) sample *= 2
    val decoded = BitmapFactory.decodeByteArray(
        source, 0, source.size,
        BitmapFactory.Options().apply { inSampleSize = sample }
    ) ?: return null

    val (w, h) = AvatarLogic.fit(decoded.width, decoded.height)
    val scaled = if (w == decoded.width && h == decoded.height) decoded
    else Bitmap.createScaledBitmap(decoded, w, h, true)

    var quality = AvatarLogic.QUALITY
    var out = ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
    // Quality is dropped before the picture is shrunk again: a face at 512 is worth more than a
    // sharp 512 that the relay would refuse for being over the ceiling.
    while (out.size() > AvatarLogic.MAX_BYTES && quality > 40) {
        quality -= 10
        out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
    }
    if (scaled !== decoded) scaled.recycle()
    decoded.recycle()
    out.toByteArray().takeIf { it.size <= AvatarLogic.MAX_BYTES }
}.getOrNull()
