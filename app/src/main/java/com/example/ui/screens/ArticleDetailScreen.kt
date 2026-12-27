package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.model.NewsArticle
import com.example.ui.theme.*
import com.example.ui.viewmodel.NewsViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArticleDetailScreen(
    article: NewsArticle,
    viewModel: NewsViewModel? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val articlesState = viewModel?.articles?.collectAsState()
    val liveArticle = articlesState?.value?.find { it.id == article.id } ?: article
    val appConfigState = viewModel?.appConfig?.collectAsState()
    val brandAppName = appConfigState?.value?.appName?.ifBlank { "CityVoice" } ?: "CityVoice"
    val likedIdsState = viewModel?.likedIds?.collectAsState()
    val isLiked = likedIdsState?.value?.contains(liveArticle.id) ?: false
    val bookmarkedIdsState = viewModel?.bookmarkedIds?.collectAsState()
    var localFallbackBookmarked by remember(article.id) { mutableStateOf(false) }
    val isBookmarked = if (viewModel != null) {
        bookmarkedIdsState?.value?.contains(liveArticle.id) == true
    } else {
        localFallbackBookmarked
    }
    var userCommentText by remember(article.id) { mutableStateOf("") }

    // Auto-close reader screen if this report is deleted in real time
    val deletedIdsState = viewModel?.deletedArticleIds?.collectAsState()
    LaunchedEffect(deletedIdsState?.value, article.id) {
        if (deletedIdsState?.value?.contains(article.id) == true) {
            android.widget.Toast.makeText(context, "This news report is no longer available.", android.widget.Toast.LENGTH_SHORT).show()
            onBack()
        }
    }

    // Record 1 real view once when user opens this story
    LaunchedEffect(article.id) {
        viewModel?.recordArticleView(article.id)
    }

    // Track real active reading/watch time (pauses when app goes to background)
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val latestArticle by rememberUpdatedState(liveArticle)
    DisposableEffect(article.id, lifecycleOwner) {
        var accumulatedMs = 0L
        var activeStartMs = android.os.SystemClock.elapsedRealtime()
        var isResumed = true

        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> {
                    if (isResumed) {
                        accumulatedMs += (android.os.SystemClock.elapsedRealtime() - activeStartMs).coerceAtLeast(0L)
                        isResumed = false
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    if (!isResumed) {
                        activeStartMs = android.os.SystemClock.elapsedRealtime()
                        isResumed = true
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (isResumed) {
                accumulatedMs += (android.os.SystemClock.elapsedRealtime() - activeStartMs).coerceAtLeast(0L)
            }
            val totalSeconds = accumulatedMs / 1000L
            if (totalSeconds >= 2L) {
                viewModel?.recordWatchTime(latestArticle, totalSeconds)
            }
        }
    }

    val liveComments = viewModel?.allComments?.collectAsState()?.value?.filter { it.articleId == liveArticle.id } ?: emptyList()

    val likeColor by animateColorAsState(
        targetValue = if (isLiked) BreakingRed else MaterialTheme.colorScheme.onSurface,
        label = "like_color"
    )

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
        topBar = {
            Surface(
                color = MaterialTheme.colorScheme.background,
                tonalElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalIconButton(
                        onClick = onBack,
                        shape = CircleShape,
                        modifier = Modifier.testTag("back_button"),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.ArrowBack,
                            contentDescription = "Back",
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Row(
                        modifier = Modifier.weight(1f, fill = false).padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = PrimaryIndigo.copy(alpha = 0.12f),
                            modifier = Modifier.weight(1f, fill = false)
                        ) {
                            Text(
                                text = liveArticle.category.uppercase(),
                                color = PrimaryIndigo,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = SecondaryTeal.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = liveArticle.language.uppercase(),
                                color = SecondaryTeal,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalIconButton(
                            onClick = {
                                if (viewModel != null) {
                                    val willSave = !isBookmarked
                                    viewModel.toggleBookmark(liveArticle.id)
                                    android.widget.Toast.makeText(
                                        context,
                                        if (willSave) "Saved to Bookmarks" else "Removed from Bookmarks",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    localFallbackBookmarked = !localFallbackBookmarked
                                }
                            },
                            shape = CircleShape,
                            modifier = Modifier.testTag("detail_bookmark_button"),
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                            )
                        ) {
                            Icon(
                                imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = "Bookmark",
                                tint = if (isBookmarked) AccentAmber else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .navigationBarsPadding()
                .imePadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 8.dp)
            ) {
                val thumbnail = liveArticle.effectiveThumbnail
                if (thumbnail.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .heightIn(min = 170.dp, max = 340.dp)
                            .clip(RoundedCornerShape(24.dp))
                    ) {
                        CityVoiceImage(
                            source = thumbnail,
                            contentDescription = liveArticle.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (liveArticle.isVideoArticle) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(BreakingRed.copy(alpha = 0.9f))
                                    .clickable {
                                        val safeUri = com.example.util.SecurityHelper.safeHttpsYoutubeUri(liveArticle.youtubeUrl)
                                        if (safeUri != null) {
                                            try {
                                                context.startActivity(Intent(Intent.ACTION_VIEW, safeUri))
                                            } catch (e: Exception) {
                                                android.widget.Toast.makeText(context, "Unable to open video link.", android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                        } else {
                                            android.widget.Toast.makeText(context, "Blocked unsafe video link.", android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = "Play Video", tint = Color.White, modifier = Modifier.size(32.dp))
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }

                if (liveArticle.isVideoArticle) {
                    Button(
                        onClick = {
                            val safeUri = com.example.util.SecurityHelper.safeHttpsYoutubeUri(liveArticle.youtubeUrl)
                            if (safeUri != null) {
                                try {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, safeUri))
                                } catch (e: Exception) {
                                    android.widget.Toast.makeText(context, "Unable to open YouTube link.", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                android.widget.Toast.makeText(context, "Blocked unsafe YouTube link.", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BreakingRed),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Watch Full Story on YouTube", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                }

                // Report Type / Breaking Alert Badges
                if (liveArticle.isBreaking || liveArticle.newsType == "BREAKING" || liveArticle.newsType == "SCROLLING_TICKER") {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (liveArticle.isBreaking || liveArticle.newsType == "BREAKING") {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = BreakingRed
                            ) {
                                Text(
                                    text = "⚡ BREAKING NEWS",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.5.sp,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        } else if (liveArticle.newsType == "SCROLLING_TICKER") {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = SecondaryTeal
                            ) {
                                Text(
                                    text = "📡 LIVE TICKER",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.5.sp,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }

                // Metadata row: Location, Published Time, Read time, Views (if enabled)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = PrimaryIndigo
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "${liveArticle.location} • ${liveArticle.formattedPublishedTime}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = PrimaryIndigo,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (liveArticle.showViews) {
                            Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "${liveArticle.viewsCount} views",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("•", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(modifier = Modifier.width(6.dp))
                        }

                        Text(
                            text = "${(liveArticle.content.length / 220).coerceAtLeast(1)} min read",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Headline
                val articleFontFamily = resolveFontFamily(liveArticle.fontFamily)
                Text(
                    text = liveArticle.title,
                    style = MaterialTheme.typography.headlineMedium.copy(fontFamily = articleFontFamily),
                    fontWeight = FontWeight.ExtraBold,
                    lineHeight = 30.sp
                )

                // Editorial Summary / Lead Standfirst
                if (liveArticle.summary.isNotBlank()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = PrimaryIndigo.copy(alpha = 0.07f),
                        border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.18f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .heightIn(min = 24.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(PrimaryIndigo)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = liveArticle.summary,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = articleFontFamily),
                                fontWeight = FontWeight.Medium,
                                lineHeight = 22.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Author Card
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.linearGradient(
                                        listOf(PrimaryIndigo, SecondaryTeal)
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = liveArticle.authorName.ifBlank { "C" }.take(1).uppercase(),
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                        }

                        Spacer(modifier = Modifier.width(10.dp))

                        Column {
                            Text(
                                text = liveArticle.authorName.ifBlank { "$brandAppName Reporter" },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "$brandAppName Verified News Reporter",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // Content
                Text(
                    text = liveArticle.content,
                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = articleFontFamily),
                    lineHeight = 26.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f)
                )

                Spacer(modifier = Modifier.height(24.dp))

                // Engagement Bar (Respects showLikes toggle)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
                    shadowElevation = 2.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceAround,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (liveArticle.showLikes) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        val nowLiked = viewModel?.toggleLike(liveArticle.id, liveArticle.title) ?: !isLiked
                                        val likeMsg = if (nowLiked) "❤️ Liked report" else "Like removed"
                                        android.widget.Toast.makeText(context, likeMsg, android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                    contentDescription = null,
                                    tint = likeColor,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${liveArticle.likesCount}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = likeColor,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.FavoriteBorder, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Likes Hidden", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    val downloadPageUrl = viewModel?.resolveGitHubPagesUrl()?.ifBlank {
                                        viewModel.resolveDirectInviteDownloadUrl()
                                    }.orEmpty().ifBlank {
                                        com.example.util.GitHubReleaseService.buildGitHubPagesUrl(
                                            com.example.util.GitHubReleaseService.parseOwnerAndRepo(com.example.BuildConfig.GITHUB_RELEASE_REPO)
                                        )
                                    }
                                    val linkFooter = if (downloadPageUrl.isNotBlank()) "\n\nDownload $brandAppName app:\n$downloadPageUrl" else ""
                                    val shareText = "${liveArticle.title}\n\n${liveArticle.summary.ifBlank { liveArticle.content.take(150) }}...\n\nRead full story on $brandAppName$linkFooter"
                                    val sendIntent = Intent().apply {
                                        action = Intent.ACTION_SEND
                                        putExtra(Intent.EXTRA_TEXT, shareText)
                                        type = "text/plain"
                                    }
                                    try {
                                        context.startActivity(Intent.createChooser(sendIntent, "Share News Report via"))
                                    } catch (e: Exception) {
                                        /* ignore */
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Share,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Share",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(26.dp))

                // Comments Section (Respects showComments toggle)
                if (liveArticle.showComments) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Community Discussion",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${liveComments.size} comments",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    val authUser = com.google.firebase.Firebase.auth.currentUser
                    if (authUser != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(bottom = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AccountCircle,
                                contentDescription = null,
                                tint = PrimaryIndigo,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Commenting as ${authUser.displayName ?: authUser.email}",
                                style = MaterialTheme.typography.labelSmall,
                                color = PrimaryIndigo,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Modern Comment Input
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextField(
                                value = userCommentText,
                                onValueChange = { userCommentText = it.take(2000) },
                                placeholder = {
                                    Text(
                                        "Add a public thought...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("comment_input"),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent
                                ),
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium
                            )

                            FilledIconButton(
                                onClick = {
                                    if (Firebase.auth.currentUser == null) {
                                        android.widget.Toast.makeText(context, "Please sign in with Google to post comments.", android.widget.Toast.LENGTH_SHORT).show()
                                        return@FilledIconButton
                                    }
                                    if (userCommentText.isNotBlank()) {
                                        val textToPost = userCommentText.trim().take(2000)
                                        viewModel?.addComment(
                                            articleId = liveArticle.id,
                                            articleTitle = liveArticle.title,
                                            commentText = textToPost,
                                            onSuccess = {
                                                userCommentText = ""
                                                android.widget.Toast.makeText(context, "✅ Successfully Done! Comment posted.", android.widget.Toast.LENGTH_SHORT).show()
                                            },
                                            onError = { err ->
                                                android.widget.Toast.makeText(context, "Failed to post comment: $err", android.widget.Toast.LENGTH_LONG).show()
                                            }
                                        )
                                    }
                                },
                                modifier = Modifier.testTag("send_comment_button"),
                                shape = CircleShape,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = PrimaryIndigo
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Send,
                                    contentDescription = "Send",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Live Comments List
                    if (liveComments.isEmpty()) {
                        Text(
                            text = "No comments yet. Be the first to share your thoughts!",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    } else {
                        liveComments.forEach { comment ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(SecondaryTeal.copy(alpha = 0.15f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Person,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = SecondaryTeal
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = comment.userName.ifBlank { "Local Resident" },
                                            fontWeight = FontWeight.Bold,
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "• ${SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(comment.createdAtMillis))}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = comment.commentText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Disabled comments banner
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.CommentsDisabled, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "Public comments have been disabled for this story by the reporter.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(36.dp))
            }
        }
    }
}
