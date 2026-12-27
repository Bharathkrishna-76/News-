package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOutSine
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.AppConfig
import com.example.model.NewsArticle
import com.example.ui.theme.BackgroundDark
import com.example.ui.theme.BreakingRed
import com.example.ui.theme.OnSurfaceDark
import com.example.ui.theme.OnSurfaceVariantDark
import com.example.ui.theme.PrimaryIndigo
import com.example.ui.theme.PrimaryIndigoLight
import com.example.ui.theme.SecondaryTealLight
import com.example.ui.theme.SplashBackdropMid
import com.example.ui.theme.SplashBackdropTop
import com.example.ui.theme.SplashSkylineColor
import com.example.ui.theme.SplashWindowGlow
import com.example.ui.theme.SurfaceDark
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

private val SPLASH_LANGUAGE_DESKS = listOf("ಕನ್ನಡ", "English", "తెలుగు", "हिंदी")

/**
 * Content-driven animated broadcast splash screen tailored to CityVoice's hyper-local
 * civic journalism identity:
 * - Seamless #1D1A4F cold-start continuation from Android native splash theme
 * - Animated rising city skyline with glowing windows & radio broadcast mast
 * - Concentric expanding broadcast sonar waves around the CityVoice megaphone emblem
 * - Real-time 7-bar voice equalizer waveform + pulsing LIVE badge
 * - Sequential tuning across CityVoice's 4 regional language desks
 * - Live Newsroom Wire card that locks onto the latest breaking/top Firestore headline
 */
@Composable
fun CityVoiceSplashScreen(
    appConfig: AppConfig,
    articles: List<NewsArticle>,
    onSplashFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val emblemScale = remember { Animatable(0.76f) }
    val skylineRise = remember { Animatable(0f) }
    val signalProgress = remember { Animatable(0f) }

    var showWordmark by remember { mutableStateOf(false) }
    var showLanguageDesks by remember { mutableStateOf(false) }
    var showWireCard by remember { mutableStateOf(false) }
    var activeLanguageIndex by remember { mutableIntStateOf(0) }
    var canSkip by remember { mutableStateOf(false) }
    var hasFinished by remember { mutableStateOf(false) }

    fun finishOnce() {
        if (!hasFinished) {
            hasFinished = true
            onSplashFinished()
        }
    }

    // Prioritize breaking headline if loaded, otherwise latest top feed story
    val featuredHeadlineArticle = remember(articles) {
        articles.firstOrNull {
            it.isBreaking || it.newsType.equals("BREAKING", ignoreCase = true)
        } ?: articles.firstOrNull { it.title.isNotBlank() }
    }

    LaunchedEffect(Unit) {
        launch {
            emblemScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow
                )
            )
        }
        launch {
            delay(80)
            skylineRise.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 820, easing = FastOutSlowInEasing)
            )
        }
        launch {
            delay(180)
            signalProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 2050, easing = FastOutSlowInEasing)
            )
        }
        launch {
            delay(260)
            showWordmark = true
            delay(220)
            showLanguageDesks = true
            delay(180)
            showWireCard = true
            canSkip = true
        }
        launch {
            // Cycle highlight across the 4 regional newsroom desks during splash
            delay(480)
            for (i in 0 until 6) {
                activeLanguageIndex = i % SPLASH_LANGUAGE_DESKS.size
                delay(300)
            }
        }
        delay(2350)
        finishOnce()
    }

    val infiniteTransition = rememberInfiniteTransition(label = "cityvoice_splash_loop")

    val wave1 by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "broadcast_wave_1"
    )
    val wave2 by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, delayMillis = 630, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "broadcast_wave_2"
    )
    val wave3 by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, delayMillis = 1260, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "broadcast_wave_3"
    )
    val livePulse by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse
        ),
        label = "live_dot_pulse"
    )
    val equalizerPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "voice_equalizer_phase"
    )
    val windowTwinkle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "city_window_twinkle"
    )

    val brandTitle = appConfig.appName.trim().ifBlank { stringResource(R.string.app_name) }
    val brandTagline = appConfig.tagline.trim().ifBlank { "Live Local News & Public Voice" }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("cityvoice_splash_screen")
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        SplashBackdropTop,
                        SplashBackdropMid,
                        BackgroundDark
                    )
                )
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { if (canSkip) finishOnce() }
            )
    ) {
        // Ambient editorial glow + rising city skyline silhouette drawn dynamically to container size
        CitySkylineBackdropCanvas(
            riseProgress = skylineRise.value,
            twinklePhase = windowTwinkle,
            signalArcPhase = wave1,
            modifier = Modifier.fillMaxSize()
        )

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            val isCompactHeight = maxHeight < 520.dp
            val sonarSize = if (isCompactHeight) 144.dp else 216.dp
            val emblemSize = if (isCompactHeight) 88.dp else 124.dp
            val liveBottomPadding = if (isCompactHeight) 14.dp else 34.dp
            val sectionGap = if (isCompactHeight) 10.dp else 20.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 12.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top editorial edition header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .alpha(if (showWordmark) 0.9f else 0f)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(SecondaryTealLight.copy(alpha = livePulse))
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.splash_edition_label),
                    style = MaterialTheme.typography.labelSmall.copy(
                        letterSpacing = 2.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = OnSurfaceVariantDark,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Centerpiece: Broadcast sonar waves + CityVoice emblem + equalizer + wordmark
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.widthIn(max = 520.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(sonarSize)
                ) {
                    // Expanding concentric broadcast sonar rings
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val minRadius = size.minDimension * 0.25f
                        val maxRadius = size.minDimension * 0.49f

                        listOf(
                            wave1 to SecondaryTealLight,
                            wave2 to PrimaryIndigoLight,
                            wave3 to BreakingRed
                        ).forEach { (progress, ringColor) ->
                            val radius = minRadius + (maxRadius - minRadius) * progress
                            val alpha = (1f - progress) * 0.55f
                            if (alpha > 0.01f) {
                                drawCircle(
                                    color = ringColor.copy(alpha = alpha),
                                    radius = radius,
                                    center = center,
                                    style = Stroke(width = (3.5f - progress * 2f).dp.toPx())
                                )
                            }
                        }
                    }

                    // Crisp circular emblem container matching the custom CityVoice launcher icon
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(emblemSize)
                            .scale(emblemScale.value)
                            .clip(CircleShape)
                            .background(SplashBackdropTop)
                            .border(
                                width = 2.dp,
                                brush = Brush.linearGradient(
                                    colors = listOf(
                                        SecondaryTealLight.copy(alpha = 0.85f),
                                        PrimaryIndigoLight.copy(alpha = 0.9f),
                                        BreakingRed.copy(alpha = 0.75f)
                                    )
                                ),
                                shape = CircleShape
                            )
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.cityvoice_app_icon_1795931537117),
                            contentDescription = stringResource(R.string.splash_icon_desc),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(CircleShape)
                        )
                    }

                    // Pulsing LIVE broadcast badge anchored at bottom-right of emblem
                    Surface(
                        color = BreakingRed,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.5.dp, SplashBackdropTop),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = liveBottomPadding)
                            .scale(emblemScale.value)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = livePulse))
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = stringResource(R.string.splash_live_badge),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 1.2.sp,
                                    fontSize = 10.sp
                                ),
                                color = Color.White
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // 7-bar animated Voice-of-the-City broadcast equalizer
                VoiceEqualizerWaveform(
                    phase = equalizerPhase,
                    modifier = Modifier
                        .width(126.dp)
                        .height(26.dp)
                )

                Spacer(modifier = Modifier.height(18.dp))

                // Editorial wordmark + tagline staggered reveal
                AnimatedVisibility(
                    visible = showWordmark,
                    enter = fadeIn(tween(420)) + slideInVertically(
                        initialOffsetY = { it / 3 },
                        animationSpec = tween(420, easing = FastOutSlowInEasing)
                    )
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = brandTitle,
                            style = MaterialTheme.typography.headlineLarge.copy(
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = (-0.5).sp
                            ),
                            color = OnSurfaceDark,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = brandTagline,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 0.2.sp
                            ),
                            color = OnSurfaceVariantDark,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(sectionGap))

                // Multilingual regional news desk chips lighting up sequentially
                AnimatedVisibility(
                    visible = showLanguageDesks,
                    enter = fadeIn(tween(380)) + slideInVertically(
                        initialOffsetY = { it / 2 },
                        animationSpec = tween(380, easing = FastOutSlowInEasing)
                    )
                ) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SPLASH_LANGUAGE_DESKS.forEachIndexed { index, lang ->
                            val isTuned = index == activeLanguageIndex
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (isTuned) {
                                    PrimaryIndigo.copy(alpha = 0.35f)
                                } else {
                                    SurfaceDark.copy(alpha = 0.65f)
                                },
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isTuned) {
                                        SecondaryTealLight.copy(alpha = 0.85f)
                                    } else {
                                        OnSurfaceVariantDark.copy(alpha = 0.22f)
                                    }
                                )
                            ) {
                                Text(
                                    text = lang,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (isTuned) FontWeight.Bold else FontWeight.Medium
                                    ),
                                    color = if (isTuned) OnSurfaceDark else OnSurfaceVariantDark,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Bottom Live Newsroom Wire card synced to live Firestore content
            AnimatedVisibility(
                visible = showWireCard,
                enter = fadeIn(tween(420)) + slideInVertically(
                    initialOffsetY = { it / 2 },
                    animationSpec = tween(420, easing = FastOutSlowInEasing)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .padding(bottom = 6.dp)
            ) {
                LiveNewsroomWireCard(
                    article = featuredHeadlineArticle,
                    livePulse = livePulse,
                    signalProgress = signalProgress.value
                )
            }
        }
        }
    }
}

@Composable
private fun VoiceEqualizerWaveform(
    phase: Float,
    modifier: Modifier = Modifier
) {
    val barProfiles = remember {
        listOf(
            0.42f to 0.0f,
            0.70f to 0.9f,
            0.95f to 1.8f,
            1.00f to 2.7f,
            0.90f to 3.6f,
            0.68f to 4.5f,
            0.44f to 5.4f
        )
    }

    Canvas(modifier = modifier) {
        val barCount = barProfiles.size
        val barWidth = size.width / (barCount * 2f - 1f)
        val centerY = size.height / 2f

        barProfiles.forEachIndexed { index, (weight, offsetPhase) ->
            val wave = ((sin((phase + offsetPhase).toDouble()).toFloat() + 1f) * 0.5f)
            val barHeight = (size.height * (0.24f + 0.76f * weight * wave)).coerceAtLeast(4f)
            val x = index * (barWidth * 2f) + barWidth / 2f
            val color = when {
                index == 3 -> BreakingRed
                index == 2 || index == 4 -> SecondaryTealLight
                else -> PrimaryIndigoLight
            }
            drawLine(
                color = color,
                start = Offset(x, centerY - barHeight / 2f),
                end = Offset(x, centerY + barHeight / 2f),
                strokeWidth = barWidth.coerceAtMost(5.dp.toPx()),
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
private fun LiveNewsroomWireCard(
    article: NewsArticle?,
    livePulse: Float,
    signalProgress: Float
) {
    val isBreaking = article != null &&
        (article.isBreaking || article.newsType.equals("BREAKING", ignoreCase = true))
    val wireLabel = when {
        isBreaking -> stringResource(R.string.splash_breaking_wire)
        article != null -> stringResource(R.string.splash_latest_wire)
        else -> stringResource(R.string.splash_tuning_wire)
    }
    val headlineText = article?.title?.trim().takeIf { !it.isNullOrBlank() }
        ?: stringResource(R.string.splash_default_wire_headline)
    val metaChip = article?.let {
        listOf(it.category.trim(), it.location.trim())
            .filter { part -> part.isNotBlank() }
            .joinToString(" • ")
    }.orEmpty()

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceDark.copy(alpha = 0.84f),
        border = BorderStroke(
            width = 1.dp,
            color = if (isBreaking) {
                BreakingRed.copy(alpha = 0.45f)
            } else {
                PrimaryIndigoLight.copy(alpha = 0.28f)
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                (if (isBreaking) BreakingRed else SecondaryTealLight)
                                    .copy(alpha = livePulse)
                            )
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = wireLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.1.sp
                        ),
                        color = if (isBreaking) BreakingRed else SecondaryTealLight,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (metaChip.isNotBlank()) {
                    Text(
                        text = metaChip,
                        style = MaterialTheme.typography.labelSmall,
                        color = OnSurfaceVariantDark,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            AnimatedContent(
                targetState = headlineText,
                transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(180)) },
                label = "splash_wire_headline"
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.Medium,
                        lineHeight = 18.sp
                    ),
                    color = OnSurfaceDark,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Animated newsroom signal lock bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(OnSurfaceVariantDark.copy(alpha = 0.2f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction = signalProgress.coerceIn(0.05f, 1f))
                        .height(3.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    PrimaryIndigo,
                                    SecondaryTealLight,
                                    BreakingRed
                                )
                            )
                        )
                )
            }
        }
    }
}

/**
 * Draws an ambient broadcast spotlight and a responsive rising city skyline silhouette
 * with subtly twinkling editorial office windows and a transmitting radio tower.
 */
@Composable
private fun CitySkylineBackdropCanvas(
    riseProgress: Float,
    twinklePhase: Float,
    signalArcPhase: Float,
    modifier: Modifier = Modifier
) {
    // Normalized building definitions: (startXFraction, widthFraction, heightFraction)
    val buildings = remember {
        listOf(
            Triple(0.00f, 0.10f, 0.12f),
            Triple(0.09f, 0.08f, 0.19f),
            Triple(0.16f, 0.11f, 0.15f),
            Triple(0.26f, 0.09f, 0.24f),
            Triple(0.34f, 0.10f, 0.16f),
            Triple(0.43f, 0.13f, 0.27f), // Center broadcast tower base
            Triple(0.55f, 0.09f, 0.18f),
            Triple(0.63f, 0.11f, 0.23f),
            Triple(0.73f, 0.09f, 0.15f),
            Triple(0.81f, 0.10f, 0.20f),
            Triple(0.90f, 0.11f, 0.13f)
        )
    }

    Canvas(modifier = modifier) {
        // Subtle radial ambient glow behind center emblem
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    PrimaryIndigo.copy(alpha = 0.26f),
                    SecondaryTealLight.copy(alpha = 0.08f),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.5f, size.height * 0.40f),
                radius = size.minDimension * 0.65f
            ),
            radius = size.minDimension * 0.65f,
            center = Offset(size.width * 0.5f, size.height * 0.40f)
        )

        if (riseProgress <= 0.01f) return@Canvas

        val baseY = size.height
        val maxSkylineHeight = size.height * 0.42f

        buildings.forEachIndexed { idx, (xFrac, wFrac, hFrac) ->
            val bWidth = size.width * wFrac
            val bHeight = maxSkylineHeight * hFrac * riseProgress
            val left = size.width * xFrac
            val top = baseY - bHeight

            drawRoundRect(
                color = SplashSkylineColor.copy(alpha = 0.42f),
                topLeft = Offset(left, top),
                size = Size(bWidth, bHeight + 8f),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            )

            // Lit windows on taller buildings
            if (riseProgress > 0.45f && bWidth > 18.dp.toPx()) {
                val cols = 2
                val rows = ((bHeight / 20.dp.toPx()).toInt()).coerceIn(1, 5)
                val winW = (bWidth * 0.18f).coerceAtLeast(3.dp.toPx())
                val winH = 4.dp.toPx()
                val gapX = bWidth / (cols + 1)

                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        val pulse = ((sin((twinklePhase + idx * 0.7f + r * 1.1f + c * 1.7f).toDouble()).toFloat() + 1f) * 0.5f)
                        val winAlpha = (0.08f + pulse * 0.26f) * riseProgress
                        drawRect(
                            color = SplashWindowGlow.copy(alpha = winAlpha),
                            topLeft = Offset(
                                x = left + gapX * (c + 1) - winW / 2f,
                                y = top + 12.dp.toPx() + r * 16.dp.toPx()
                            ),
                            size = Size(winW, winH)
                        )
                    }
                }
            }
        }

        // Center rooftop broadcast mast with subtle signal arcs
        val mastX = size.width * 0.495f
        val centerTowerTop = baseY - (maxSkylineHeight * 0.27f * riseProgress)
        val mastHeight = 26.dp.toPx() * riseProgress
        val mastTipY = centerTowerTop - mastHeight

        drawLine(
            color = PrimaryIndigoLight.copy(alpha = 0.45f * riseProgress),
            start = Offset(mastX, centerTowerTop),
            end = Offset(mastX, mastTipY),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round
        )
        drawCircle(
            color = BreakingRed.copy(alpha = 0.75f * riseProgress),
            radius = 3.dp.toPx(),
            center = Offset(mastX, mastTipY)
        )

        val arcRadius = (10.dp.toPx() + signalArcPhase * 22.dp.toPx()) * riseProgress
        val arcAlpha = (1f - signalArcPhase) * 0.35f * riseProgress
        if (arcAlpha > 0.01f) {
            drawCircle(
                color = SecondaryTealLight.copy(alpha = arcAlpha),
                radius = arcRadius,
                center = Offset(mastX, mastTipY),
                style = Stroke(width = 1.5.dp.toPx())
            )
        }
    }
}
