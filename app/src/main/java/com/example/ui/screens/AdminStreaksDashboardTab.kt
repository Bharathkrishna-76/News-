package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.StreakCalculator
import com.example.model.UserStreak
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class StreakFilter(val label: String) {
    ALL("All"),
    ACTIVE_TODAY("Active Today"),
    AT_RISK("At Risk"),
    LOYAL_7_PLUS("7+ Days"),
    INACTIVE("Inactive")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdminStreaksDashboardTab(
    streaks: List<UserStreak>,
    onRefresh: () -> Unit = {}
) {
    LaunchedEffect(Unit) {
        onRefresh()
    }

    val todayDate = remember { StreakCalculator.todayDateString() }
    val yesterdayDate = remember { StreakCalculator.yesterdayDateString() }
    val last7Dates = remember { StreakCalculator.lastNDates(7) }

    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(StreakFilter.ALL) }

    val activeTodayCount = remember(streaks, todayDate) {
        streaks.count { it.isCheckedInToday(todayDate) }
    }
    val multiDayStreakCount = remember(streaks, todayDate, yesterdayDate) {
        streaks.count { it.effectiveCurrentStreak(todayDate, yesterdayDate) >= 2 }
    }
    val atRiskCount = remember(streaks, todayDate, yesterdayDate) {
        streaks.count { it.isAtRisk(todayDate, yesterdayDate) }
    }
    val topStreakDays = remember(streaks, todayDate, yesterdayDate) {
        streaks.maxOfOrNull { maxOf(it.effectiveCurrentStreak(todayDate, yesterdayDate), it.longestStreakDays) } ?: 0
    }

    val dailyActiveCounts = remember(streaks, last7Dates) {
        last7Dates.map { date ->
            date to streaks.count { date in it.activeDates || it.lastActiveDate == date }
        }
    }
    val maxDailyCount = remember(dailyActiveCounts) {
        (dailyActiveCounts.maxOfOrNull { it.second } ?: 1).coerceAtLeast(1)
    }

    val filteredStreaks = remember(streaks, searchQuery, selectedFilter, todayDate, yesterdayDate) {
        streaks.filter { entry ->
            val effective = entry.effectiveCurrentStreak(todayDate, yesterdayDate)
            val matchesFilter = when (selectedFilter) {
                StreakFilter.ALL -> true
                StreakFilter.ACTIVE_TODAY -> entry.isCheckedInToday(todayDate)
                StreakFilter.AT_RISK -> entry.isAtRisk(todayDate, yesterdayDate)
                StreakFilter.LOYAL_7_PLUS -> effective >= 7 || entry.longestStreakDays >= 7
                StreakFilter.INACTIVE -> effective == 0
            }
            val matchesQuery = searchQuery.isBlank() ||
                entry.userName.contains(searchQuery, ignoreCase = true) ||
                entry.userEmail.contains(searchQuery, ignoreCase = true) ||
                entry.role.contains(searchQuery, ignoreCase = true) ||
                entry.priorityTier(todayDate, yesterdayDate).contains(searchQuery, ignoreCase = true)
            matchesFilter && matchesQuery
        }.sortedWith(
            compareByDescending<UserStreak> { it.effectiveCurrentStreak(todayDate, yesterdayDate) }
                .thenByDescending { it.longestStreakDays }
                .thenByDescending { it.totalActiveDays }
                .thenByDescending { it.lastActiveMillis }
        )
    }

    val flameOrange = Color(0xFFFF6B35)

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 840.dp)
            .fillMaxHeight()
            .testTag("admin_streaks_dashboard"),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Active User Streaks",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "Daily APK retention, consecutive active days & reader loyalty",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalIconButton(
                    onClick = onRefresh,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh Streaks")
                }
            }
        }

        // KPI Hero Grid (2 rows x 2 cards)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StreakKpiCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Default.Today,
                        tint = SuccessGreen,
                        value = "$activeTodayCount",
                        label = "Active Today",
                        subtitle = "Opened APK today"
                    )
                    StreakKpiCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Default.LocalFireDepartment,
                        tint = flameOrange,
                        value = "${topStreakDays}d",
                        label = "Top Streak",
                        subtitle = "Highest user run"
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StreakKpiCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Default.TrendingUp,
                        tint = PrimaryIndigo,
                        value = "$multiDayStreakCount",
                        label = "On 2+ Day Streak",
                        subtitle = "Returning daily users"
                    )
                    StreakKpiCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Default.NotificationImportant,
                        tint = AccentAmber,
                        value = "$atRiskCount",
                        label = "At Risk Today",
                        subtitle = "Need today check-in"
                    )
                }
            }
        }

        // 7-Day Daily Active Users Chart
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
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
                                imageVector = Icons.Default.BarChart,
                                contentDescription = null,
                                tint = flameOrange,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "7-Day Daily Active Readers",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = "${streaks.size} tracked",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(108.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.Bottom
                    ) {
                        dailyActiveCounts.forEach { (dateStr, count) ->
                            val isToday = dateStr == todayDate
                            val fraction = (count.toFloat() / maxDailyCount.toFloat()).coerceIn(0.08f, 1f)
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Bottom,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = "$count",
                                    fontSize = 10.sp,
                                    fontWeight = if (isToday) FontWeight.ExtraBold else FontWeight.SemiBold,
                                    color = if (isToday) flameOrange else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Box(
                                    modifier = Modifier
                                        .width(20.dp)
                                        .height((62f * fraction).dp)
                                        .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                                        .background(
                                            if (isToday) {
                                                Brush.verticalGradient(listOf(flameOrange, AccentAmber))
                                            } else if (count > 0) {
                                                Brush.verticalGradient(listOf(PrimaryIndigo, SecondaryTeal))
                                            } else {
                                                Brush.verticalGradient(
                                                    listOf(
                                                        MaterialTheme.colorScheme.surfaceVariant,
                                                        MaterialTheme.colorScheme.surfaceVariant
                                                    )
                                                )
                                            }
                                        )
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (isToday) "Today" else StreakCalculator.shortDayLabel(dateStr),
                                    fontSize = 10.sp,
                                    fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isToday) flameOrange else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // Search & Filter Bar
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search reader name, email, role or tier...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotBlank()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StreakFilter.entries.forEach { filter ->
                        val selected = selectedFilter == filter
                        FilterChip(
                            selected = selected,
                            onClick = { selectedFilter = filter },
                            label = {
                                val count = when (filter) {
                                    StreakFilter.ALL -> streaks.size
                                    StreakFilter.ACTIVE_TODAY -> activeTodayCount
                                    StreakFilter.AT_RISK -> atRiskCount
                                    StreakFilter.LOYAL_7_PLUS -> streaks.count {
                                        it.effectiveCurrentStreak(todayDate, yesterdayDate) >= 7 || it.longestStreakDays >= 7
                                    }
                                    StreakFilter.INACTIVE -> streaks.count {
                                        it.effectiveCurrentStreak(todayDate, yesterdayDate) == 0
                                    }
                                }
                                Text("${filter.label} ($count)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = flameOrange.copy(alpha = 0.16f),
                                selectedLabelColor = flameOrange
                            )
                        )
                    }
                }
            }
        }

        // Empty State or Leaderboard Items
        if (filteredStreaks.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocalFireDepartment,
                            contentDescription = null,
                            tint = flameOrange.copy(alpha = 0.7f),
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "No User Streaks Match Filter",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "As readers and reporters open the CityVoice APK daily, their active streaks and 7-day check-ins appear here in real time.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            itemsIndexed(filteredStreaks, key = { _, item -> item.id }) { index, streak ->
                UserStreakDashboardCard(
                    rank = index + 1,
                    streak = streak,
                    todayDate = todayDate,
                    yesterdayDate = yesterdayDate,
                    last7Dates = last7Dates
                )
            }
        }
    }
    }
}

@Composable
private fun StreakKpiCard(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    tint: Color,
    value: String,
    label: String,
    subtitle: String
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = tint.copy(alpha = 0.08f)),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.25f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                Text(
                    text = value,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = tint
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UserStreakDashboardCard(
    rank: Int,
    streak: UserStreak,
    todayDate: String,
    yesterdayDate: String,
    last7Dates: List<String>
) {
    val flameOrange = Color(0xFFFF6B35)
    val effectiveStreak = streak.effectiveCurrentStreak(todayDate, yesterdayDate)
    val checkedInToday = streak.isCheckedInToday(todayDate)
    val atRisk = streak.isAtRisk(todayDate, yesterdayDate)
    val tier = streak.priorityTier(todayDate, yesterdayDate)

    val statusText = when {
        checkedInToday -> "Active Today"
        atRisk -> "At Risk"
        else -> "Inactive"
    }
    val statusColor = when {
        checkedInToday -> SuccessGreen
        atRisk -> AccentAmber
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val rankColor = when (rank) {
        1 -> Color(0xFFFFB300)
        2 -> Color(0xFF90A4AE)
        3 -> Color(0xFFCD7F32)
        else -> PrimaryIndigo
    }

    val formattedTime = remember(streak.lastActiveMillis) {
        if (streak.lastActiveMillis > 0L) {
            SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date(streak.lastActiveMillis))
        } else if (streak.lastActiveDate.isNotBlank()) {
            streak.lastActiveDate
        } else {
            "Recently"
        }
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (rank <= 3 && effectiveStreak > 0) 1.3.dp else 1.dp,
            color = if (rank <= 3 && effectiveStreak > 0) rankColor.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(rankColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "#$rank",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = rankColor
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = streak.userName.ifBlank { "Citizen Reader" },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = PrimaryIndigo.copy(alpha = 0.12f)
                        ) {
                            Text(
                                text = streak.role.ifBlank { "READER" },
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryIndigo,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = streak.userEmail.ifBlank { "Device Reader • Last seen $formattedTime" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = flameOrange.copy(alpha = 0.14f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocalFireDepartment,
                            contentDescription = null,
                            tint = flameOrange,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "${effectiveStreak}d",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 13.sp,
                            color = flameOrange
                        )
                    }
                }
            }

            // Metrics & Status Row
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = statusColor.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = statusText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = statusColor,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = SecondaryTeal.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = "Tier: $tier",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = SecondaryTeal,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Text(
                    text = "Best ${streak.longestStreakDays}d • ${streak.totalActiveDays} total • ${streak.todayReadStoriesCount} read today",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
            }

            // 7-Day Activity Dots
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Last 7 Days:",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    last7Dates.forEach { date ->
                        val active = date in streak.activeDates || streak.lastActiveDate == date
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (active) flameOrange else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (active) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Active",
                                        tint = Color.White,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                            Text(
                                text = StreakCalculator.shortDayLabel(date),
                                fontSize = 9.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
