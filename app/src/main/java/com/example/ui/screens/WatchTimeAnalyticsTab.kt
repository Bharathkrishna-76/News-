package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.ArticleComment
import com.example.model.NewsArticle
import com.example.model.WatchTimeEntry
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class WatchTimeViewMode(val label: String) {
    BY_USER("By Users"),
    BY_STORY("By Stories"),
    RECENT_LOGS("Activity Log")
}

private data class UserWatchAggregate(
    val userKey: String,
    val userName: String,
    val userEmail: String,
    val totalSeconds: Long,
    val sessionsCount: Int,
    val storiesReadCount: Int,
    val lastWatchedTitle: String,
    val lastWatchedMillis: Long
)

fun formatWatchDuration(totalSeconds: Long): String {
    if (totalSeconds <= 0L) return "0s"
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return when {
        hours > 0L -> "${hours}h ${minutes}m"
        minutes > 0L -> "${minutes}m ${seconds}s"
        else -> "${seconds}s"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WatchTimeAnalyticsTab(
    watchLogs: List<WatchTimeEntry>,
    articles: List<NewsArticle>,
    comments: List<ArticleComment>,
    isAdmin: Boolean,
    currentUserDisplayName: String,
    onRefresh: () -> Unit = {}
) {
    LaunchedEffect(Unit) {
        onRefresh()
    }

    var viewMode by remember(isAdmin) {
        mutableStateOf(if (isAdmin) WatchTimeViewMode.BY_USER else WatchTimeViewMode.BY_STORY)
    }
    var searchQuery by remember { mutableStateOf("") }
    var onlyMyStories by remember { mutableStateOf(false) }

    val relevantArticleIds = remember(articles, onlyMyStories, currentUserDisplayName) {
        if (!onlyMyStories || currentUserDisplayName.isBlank()) {
            null
        } else {
            articles.filter {
                it.authorName.equals(currentUserDisplayName, ignoreCase = true)
            }.map { it.id }.toSet()
        }
    }

    val scopedLogs = remember(watchLogs, relevantArticleIds, searchQuery) {
        watchLogs.filter { entry ->
            val matchesScope = relevantArticleIds == null || entry.articleId in relevantArticleIds
            val matchesQuery = searchQuery.isBlank() ||
                entry.userName.contains(searchQuery, ignoreCase = true) ||
                entry.userEmail.contains(searchQuery, ignoreCase = true) ||
                entry.articleTitle.contains(searchQuery, ignoreCase = true)
            matchesScope && matchesQuery
        }
    }

    val scopedArticles = remember(articles, relevantArticleIds, searchQuery) {
        articles.filter { article ->
            val matchesScope = relevantArticleIds == null || article.id in relevantArticleIds
            val matchesQuery = searchQuery.isBlank() ||
                article.title.contains(searchQuery, ignoreCase = true) ||
                article.authorName.contains(searchQuery, ignoreCase = true)
            matchesScope && matchesQuery
        }
    }

    val totalWatchSecondsFromLogs = remember(scopedLogs) {
        scopedLogs.sumOf { it.durationSeconds.coerceAtLeast(0L) }
    }
    val totalWatchSeconds = remember(totalWatchSecondsFromLogs, scopedArticles) {
        val fromArticles = scopedArticles.sumOf { it.totalWatchTimeSeconds.coerceAtLeast(0L) }
        maxOf(totalWatchSecondsFromLogs, fromArticles)
    }

    val userAggregates = remember(scopedLogs) {
        scopedLogs
            .groupBy { entry ->
                entry.userEmail.trim().lowercase().ifBlank {
                    entry.userId.ifBlank { entry.userName.ifBlank { "reader" } }
                }
            }
            .map { (key, list) ->
                val newest = list.maxByOrNull { it.effectiveTimestampMillis } ?: list.first()
                UserWatchAggregate(
                    userKey = key,
                    userName = list.firstNotNullOfOrNull { it.userName.takeIf { n -> n.isNotBlank() && n != "Citizen Reader" } }
                        ?: newest.userName.ifBlank { "Citizen Reader" },
                    userEmail = list.firstNotNullOfOrNull { it.userEmail.takeIf { e -> e.isNotBlank() } }.orEmpty(),
                    totalSeconds = list.sumOf { it.durationSeconds.coerceAtLeast(0L) },
                    sessionsCount = list.size,
                    storiesReadCount = list.map { it.articleId }.distinct().size,
                    lastWatchedTitle = newest.articleTitle,
                    lastWatchedMillis = newest.effectiveTimestampMillis
                )
            }
            .sortedByDescending { it.totalSeconds }
    }

    val totalRealViews = remember(scopedArticles) { scopedArticles.sumOf { it.viewsCount } }
    val totalRealLikes = remember(scopedArticles) { scopedArticles.sumOf { it.likesCount } }
    val avgSecondsPerSession = remember(totalWatchSeconds, scopedLogs) {
        if (scopedLogs.isNotEmpty()) totalWatchSeconds / scopedLogs.size else 0L
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 840.dp)
            .fillMaxHeight()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "⏱️ Users Watch Time & Engagement",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (isAdmin) "Live reader watch time, real views, likes & comments across all mobiles"
                    else "Real-time reader watch duration and engagement across published news",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            IconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh watch time", tint = PrimaryIndigo)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Summary Stats Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = PrimaryIndigo.copy(alpha = 0.08f),
            border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.22f))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 12.dp, horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)
            ) {
                WatchStatBox("Total Watch", formatWatchDuration(totalWatchSeconds), PrimaryIndigo)
                WatchStatBox("Readers", "${userAggregates.size}", SecondaryTeal)
                WatchStatBox("Real Views", "$totalRealViews", Color(0xFF0284C7))
                WatchStatBox("Real Likes", "$totalRealLikes", BreakingRed)
                WatchStatBox("Avg Read", formatWatchDuration(avgSecondsPerSession), AccentAmber)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search user name, email, or story...", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = PrimaryIndigo) },
            trailingIcon = if (searchQuery.isNotEmpty()) {
                { IconButton(onClick = { searchQuery = "" }) { Icon(Icons.Default.Close, contentDescription = "Clear") } }
            } else null,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            singleLine = true
        )

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WatchTimeViewMode.entries.forEach { mode ->
                FilterChip(
                    selected = viewMode == mode,
                    onClick = { viewMode = mode },
                    label = { Text(mode.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                    shape = RoundedCornerShape(12.dp)
                )
            }

            if (!isAdmin && currentUserDisplayName.isNotBlank()) {
                FilterChip(
                    selected = onlyMyStories,
                    onClick = { onlyMyStories = !onlyMyStories },
                    label = { Text("Mine", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                    shape = RoundedCornerShape(12.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        when (viewMode) {
            WatchTimeViewMode.BY_USER -> {
                if (userAggregates.isEmpty()) {
                    WatchTimeEmptyState("No user watch time recorded yet.\nWatch time starts tracking automatically as readers open stories.")
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 80.dp)
                    ) {
                        items(userAggregates, key = { it.userKey }) { agg ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(42.dp)
                                            .clip(CircleShape)
                                            .background(PrimaryIndigo.copy(alpha = 0.14f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = agg.userName.take(1).uppercase(),
                                            color = PrimaryIndigo,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 17.sp
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = agg.userName,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (agg.userEmail.isNotBlank()) {
                                            Text(
                                                text = agg.userEmail,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "${agg.storiesReadCount} stories • ${agg.sessionsCount} reads",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SecondaryTeal,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        if (agg.lastWatchedTitle.isNotBlank()) {
                                            Text(
                                                text = "Last: ${agg.lastWatchedTitle}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(8.dp))

                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = PrimaryIndigo.copy(alpha = 0.12f)
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            Text(
                                                text = formatWatchDuration(agg.totalSeconds),
                                                color = PrimaryIndigo,
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = 14.sp
                                            )
                                            Text(
                                                text = "Watch Time",
                                                color = PrimaryIndigo.copy(alpha = 0.8f),
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            WatchTimeViewMode.BY_STORY -> {
                val sortedStories = remember(scopedArticles, scopedLogs) {
                    val logsByArticle = scopedLogs.groupBy { it.articleId }
                    scopedArticles.sortedByDescending { article ->
                        val logSecs = logsByArticle[article.id]?.sumOf { it.durationSeconds } ?: 0L
                        maxOf(article.totalWatchTimeSeconds, logSecs)
                    }
                }
                if (sortedStories.isEmpty()) {
                    WatchTimeEmptyState("No stories match the current filter.")
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 80.dp)
                    ) {
                        items(sortedStories.distinctBy { it.id }, key = { it.id }) { article ->
                            val articleLogs = scopedLogs.filter { it.articleId == article.id }
                            val logSeconds = articleLogs.sumOf { it.durationSeconds }
                            val realWatchSeconds = maxOf(article.totalWatchTimeSeconds, logSeconds)
                            val realCommentsCount = comments.count { it.articleId == article.id }
                            val uniqueReaders = articleLogs.map {
                                it.userEmail.ifBlank { it.userId.ifBlank { it.userName } }
                            }.distinct().size

                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${article.category} • By ${article.authorName}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = PrimaryIndigo,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = SecondaryTeal.copy(alpha = 0.14f)
                                        ) {
                                            Text(
                                                text = "⏱️ ${formatWatchDuration(realWatchSeconds)}",
                                                color = SecondaryTeal,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))

                                    Text(
                                        text = article.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    Spacer(modifier = Modifier.height(8.dp))

                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "👁️ ${article.viewsCount} views",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = "❤️ ${article.likesCount} likes",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = "💬 $realCommentsCount comments",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                        if (uniqueReaders > 0) {
                                            Text(
                                                text = "👤 $uniqueReaders readers",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = PrimaryIndigo,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            WatchTimeViewMode.RECENT_LOGS -> {
                if (scopedLogs.isEmpty()) {
                    WatchTimeEmptyState("No reading activity logged yet.")
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 80.dp)
                    ) {
                        items(scopedLogs.distinctBy { it.id }, key = { it.id }) { entry ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.22f))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Schedule,
                                        contentDescription = null,
                                        tint = PrimaryIndigo,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.articleTitle.ifBlank { "News Story" },
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${entry.userName} ${if (entry.userEmail.isNotBlank()) "(${entry.userEmail})" else ""}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (entry.effectiveTimestampMillis > 0L) {
                                            Text(
                                                text = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
                                                    .format(Date(entry.effectiveTimestampMillis)),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = PrimaryIndigo.copy(alpha = 0.12f)
                                    ) {
                                        Text(
                                            text = formatWatchDuration(entry.durationSeconds),
                                            color = PrimaryIndigo,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 12.sp,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun WatchStatBox(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.ExtraBold,
            color = color
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun WatchTimeEmptyState(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(24.dp)
        ) {
            Icon(
                imageVector = Icons.Default.HourglassEmpty,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(36.dp)
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}
