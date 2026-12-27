package com.example.ui.screens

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
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.StreakCalculator
import com.example.model.UserStreak
import com.example.ui.theme.*

private val FlameCoral = Color(0xFFFF6B35)

@Composable
fun UserStreakPill(
    streak: UserStreak?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val today = remember { StreakCalculator.todayDateString() }
    val yesterday = remember { StreakCalculator.yesterdayDateString() }
    val days = streak?.effectiveCurrentStreak(today, yesterday) ?: 1
    val activeToday = streak?.isCheckedInToday(today) ?: true

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (activeToday) FlameCoral.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        border = BorderStroke(
            width = 1.dp,
            color = if (activeToday) FlameCoral.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        ),
        modifier = modifier
            .requiredHeightIn(min = 38.dp)
            .wrapContentWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag("user_streak_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.LocalFireDepartment,
                contentDescription = "Active Streak",
                tint = if (activeToday) FlameCoral else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = "${days}d",
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                softWrap = false,
                color = if (activeToday) FlameCoral else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
fun UserStreakProfileCard(
    streak: UserStreak?,
    onOpenDetails: () -> Unit = {}
) {
    val today = remember { StreakCalculator.todayDateString() }
    val yesterday = remember { StreakCalculator.yesterdayDateString() }
    val last7Dates = remember { StreakCalculator.lastNDates(7) }
    val currentDays = streak?.effectiveCurrentStreak(today, yesterday) ?: 1
    val bestDays = maxOf(streak?.longestStreakDays ?: 1, currentDays)
    val totalDays = maxOf(streak?.totalActiveDays ?: 1, 1)
    val tier = streak?.priorityTier(today, yesterday) ?: "Starter"

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, FlameCoral.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetails)
            .testTag("profile_streak_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            FlameCoral.copy(alpha = 0.12f),
                            AccentAmber.copy(alpha = 0.08f)
                        )
                    )
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(FlameCoral.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocalFireDepartment,
                            contentDescription = "Reading Streak",
                            tint = FlameCoral,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "$currentDays-Day Active Streak",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Daily APK Priority Tier: $tier",
                            style = MaterialTheme.typography.labelSmall,
                            color = FlameCoral,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Text(
                        text = "Best ${bestDays}d • ${totalDays}d total",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // 7-Day Check-In Dots
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                last7Dates.forEach { date ->
                    val isToday = date == today
                    val active = date == today || (streak?.activeDates?.contains(date) == true) || streak?.lastActiveDate == date
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(
                                    if (active) FlameCoral else MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (active) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Active",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (isToday) "Now" else StreakCalculator.shortDayLabel(date),
                            fontSize = 10.sp,
                            fontWeight = if (isToday) FontWeight.ExtraBold else FontWeight.Medium,
                            color = if (isToday) FlameCoral else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun UserStreakDetailsDialog(
    streak: UserStreak?,
    onDismiss: () -> Unit
) {
    val today = remember { StreakCalculator.todayDateString() }
    val yesterday = remember { StreakCalculator.yesterdayDateString() }
    val last7Dates = remember { StreakCalculator.lastNDates(7) }
    val currentDays = streak?.effectiveCurrentStreak(today, yesterday) ?: 1
    val bestDays = maxOf(streak?.longestStreakDays ?: 1, currentDays)
    val totalDays = maxOf(streak?.totalActiveDays ?: 1, 1)
    val todayStories = streak?.todayReadStoriesCount ?: 0
    val tier = streak?.priorityTier(today, yesterday) ?: "Starter"

    val nextMilestone = when {
        currentDays < 3 -> 3
        currentDays < 7 -> 7
        currentDays < 14 -> 14
        currentDays < 30 -> 30
        else -> currentDays + 10
    }
    val milestoneProgress = (currentDays.toFloat() / nextMilestone.toFloat()).coerceIn(0.08f, 1f)

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(FlameCoral.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.LocalFireDepartment,
                    contentDescription = null,
                    tint = FlameCoral,
                    modifier = Modifier.size(34.dp)
                )
            }
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "$currentDays-Day Reading Streak",
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "Priority Tier: $tier",
                    style = MaterialTheme.typography.labelMedium,
                    color = FlameCoral,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Open CityVoice APK daily and read local news to keep your streak alive and earn top reader priority.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                // Stats Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StreakMiniStat(Modifier.weight(1f), "${bestDays}d", "Best Streak")
                    StreakMiniStat(Modifier.weight(1f), "${totalDays}d", "Total Days")
                    StreakMiniStat(Modifier.weight(1f), "$todayStories", "Read Today")
                }

                // 7-Day Tracker
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Last 7 Days Check-In",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            last7Dates.forEach { date ->
                                val isToday = date == today
                                val active = date == today || (streak?.activeDates?.contains(date) == true) || streak?.lastActiveDate == date
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(
                                        modifier = Modifier
                                            .size(26.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (active) FlameCoral else MaterialTheme.colorScheme.surfaceVariant
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (active) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Checked in",
                                                tint = Color.White,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = if (isToday) "Now" else StreakCalculator.shortDayLabel(date),
                                        fontSize = 10.sp,
                                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isToday) FlameCoral else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // Next Milestone Progress
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Next Priority Milestone",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                        Text(
                            text = "$currentDays / $nextMilestone days",
                            style = MaterialTheme.typography.labelSmall,
                            color = FlameCoral,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    LinearProgressIndicator(
                        progress = { milestoneProgress },
                        color = FlameCoral,
                        trackColor = FlameCoral.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                    Text(
                        text = "Milestones: 3d Rising • 7d Loyal • 14d Champion • 30d Legend",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = FlameCoral),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Keep Reading", fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
private fun StreakMiniStat(
    modifier: Modifier = Modifier,
    value: String,
    label: String
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = FlameCoral.copy(alpha = 0.08f)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                color = FlameCoral
            )
            Text(
                text = label,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
