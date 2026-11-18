package com.example.ui.screens

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.example.model.NewsArticle
import com.example.ui.theme.PrimaryIndigo
import com.example.ui.theme.SecondaryTeal
import com.example.util.ImageStorageHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun CityVoiceImage(
    source: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    fallbackUrl: String = NewsArticle.DEFAULT_NEWS_IMAGE_URL,
    showBrandedFallbackOnError: Boolean = true
) {
    val context = LocalContext.current
    val normalizedPrimary = remember(source) { ImageStorageHelper.normalizeImageUrl(source) }
    val normalizedFallback = remember(fallbackUrl) { ImageStorageHelper.normalizeImageUrl(fallbackUrl) }

    var activeUrl by remember(normalizedPrimary) {
        mutableStateOf(normalizedPrimary.ifBlank { normalizedFallback })
    }
    var triedFallback by remember(normalizedPrimary) { mutableStateOf(false) }
    var isLoading by remember(normalizedPrimary) { mutableStateOf(true) }
    var finalError by remember(normalizedPrimary) { mutableStateOf(false) }

    val isDataUri = remember(activeUrl) { activeUrl.startsWith("data:image", ignoreCase = true) }

    // Resolve data:image URIs off the main thread so feed scrolling stays smooth,
    // while keeping HTTP/HTTPS and file:// models synchronous with zero flicker.
    val resolvedData by produceState<Any?>(
        initialValue = if (isDataUri) null else ImageStorageHelper.resolveImageModel(activeUrl, context),
        key1 = activeUrl,
        key2 = context
    ) {
        value = if (isDataUri) {
            withContext(Dispatchers.IO) {
                ImageStorageHelper.resolveImageModel(activeUrl, context)
            }
        } else {
            ImageStorageHelper.resolveImageModel(activeUrl, context)
        }
    }

    val imageRequest = remember(resolvedData, activeUrl, context) {
        resolvedData?.let { model ->
            val stableKey = "cv_img_${ImageStorageHelper.stableCacheKey(activeUrl)}"
            ImageRequest.Builder(context)
                .data(model)
                .memoryCacheKey(stableKey)
                .diskCacheKey(stableKey)
                .diskCachePolicy(CachePolicy.ENABLED)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .crossfade(200)
                .build()
        }
    }

    Box(modifier = modifier) {
        if (!finalError && imageRequest != null) {
            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                contentScale = contentScale,
                onState = { state ->
                    when (state) {
                        is AsyncImagePainter.State.Loading -> {
                            isLoading = true
                        }
                        is AsyncImagePainter.State.Success -> {
                            isLoading = false
                            finalError = false
                        }
                        is AsyncImagePainter.State.Error -> {
                            Log.w("CityVoiceImage", "Failed to load image (${activeUrl.take(64)}): ${state.result.throwable.message}")
                            isLoading = false
                            if (!triedFallback && normalizedFallback.isNotBlank() && activeUrl != normalizedFallback) {
                                triedFallback = true
                                activeUrl = normalizedFallback
                                isLoading = true
                            } else {
                                finalError = true
                            }
                        }
                        is AsyncImagePainter.State.Empty -> {
                            isLoading = false
                        }
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        if ((isLoading || imageRequest == null) && !finalError) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Image,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.size(28.dp)
                )
            }
        } else if (finalError && showBrandedFallbackOnError) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                PrimaryIndigo.copy(alpha = 0.85f),
                                SecondaryTeal.copy(alpha = 0.85f)
                            )
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Newspaper,
                    contentDescription = contentDescription,
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(32.dp)
                )
            }
        }
    }
}
