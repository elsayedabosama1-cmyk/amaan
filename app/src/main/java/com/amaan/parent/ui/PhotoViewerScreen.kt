package com.amaan.parent.ui

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.amaan.parent.data.PhotoStore
import java.io.File
import kotlinx.coroutines.launch

/**
 * Full-screen photo: pinch to zoom, drag to move, save to the gallery, or share.
 * The relay never keeps a photo, so if the file is not on this device the screen says so
 * instead of showing a broken thumbnail.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoViewerScreen(path: String?, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val bitmap = rememberPhotoBitmap(path)
    var scale by remember { mutableStateOf(1f) }
    var offsetX by remember { mutableStateOf(0f) }
    var offsetY by remember { mutableStateOf(0f) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("الصورة") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                },
                actions = {
                    TextButton(onClick = {
                        if (path == null || !PhotoStore.exists(path)) {
                            scope.launch { snackbar.showSnackbar("الصورة مش موجودة على الجهاز") }
                            return@TextButton
                        }
                        val saved = PhotoStore.saveToGallery(context, path)
                        scope.launch {
                            snackbar.showSnackbar(
                                if (saved) "اتحفظت في المعرض (Pictures/Amaan)"
                                else "مقدرتش أحفظ الصورة في المعرض"
                            )
                        }
                    }) { Text("حفظ") }

                    IconButton(onClick = {
                        if (path == null || !PhotoStore.exists(path)) {
                            scope.launch { snackbar.showSnackbar("الصورة مش موجودة على الجهاز") }
                            return@IconButton
                        }
                        runCatching {
                            val uri = FileProvider.getUriForFile(
                                context,
                                context.packageName + ".fileprovider",
                                File(path)
                            )
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "image/jpeg"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(send, "مشاركة الصورة"))
                        }.onFailure {
                            scope.launch { snackbar.showSnackbar("مقدرتش أشارك الصورة") }
                        }
                    }) { Icon(Icons.Filled.Share, contentDescription = "مشاركة") }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { inner ->
        Box(
            modifier = Modifier
                .padding(inner)
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            if (bitmap == null) {
                Text(
                    "الصورة مش محفوظة على الجهاز.\nالصور بتيجي لحظة التصوير ومش بتتخزن على السيرفر، " +
                        "فلو الموبايل ده مسحها مفيش طريقة يجيبها تاني — اطلب صورة جديدة.",
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(28.dp)
                )
            } else {
                Image(
                    bitmap = bitmap,
                    contentDescription = "الصورة",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offsetX,
                            translationY = offsetY
                        )
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 8f)
                                if (scale <= 1.02f) {
                                    offsetX = 0f
                                    offsetY = 0f
                                } else {
                                    offsetX += pan.x
                                    offsetY += pan.y
                                }
                            }
                        }
                )
            }
        }
    }
}
