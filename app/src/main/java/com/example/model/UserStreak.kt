package com.example.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.ServerTimestamp
import java.io.Serializable
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class UserStreak(
    val id: String = "",
    val userId: String = "",
    val userName: String = "Citizen Reader",
    val userEmail: String = "",
    val role: String = "READER",
    val currentStreakDays: Int = 0,
    val longestStreakDays: Int = 0,
    val totalActiveDays: Int = 0,
    val todayReadStoriesCount: Int = 0,
    val lastActiveDate: String = "",
    val activeDates: List<String> = emptyList(),
    val lastActiveMillis: Long = 0L,
    @ServerTimestamp val updatedAt: Timestamp? = null
) : Serializable {

    fun isCheckedInToday(todayDate: String = StreakCalculator.todayDateString()): Boolean =
        lastActiveDate == todayDate

    fun isAtRisk(
        todayDate: String = StreakCalculator.todayDateString(),
        yesterdayDate: String = StreakCalculator.yesterdayDateString()
    ): Boolean = lastActiveDate == yesterdayDate && currentStreakDays > 0 && lastActiveDate != todayDate

    fun effectiveCurrentStreak(
        todayDate: String = StreakCalculator.todayDateString(),
        yesterdayDate: String = StreakCalculator.yesterdayDateString()
    ): Int {
        return when (lastActiveDate) {
            todayDate, yesterdayDate -> currentStreakDays.coerceAtLeast(1)
            else -> 0
        }
    }

    fun priorityTier(
        todayDate: String = StreakCalculator.todayDateString(),
        yesterdayDate: String = StreakCalculator.yesterdayDateString()
    ): String {
        val streak = effectiveCurrentStreak(todayDate, yesterdayDate)
        return when {
            streak >= 30 -> "Legend"
            streak >= 14 -> "Champion"
            streak >= 7 -> "Loyal"
            streak >= 3 -> "Rising"
            streak >= 1 -> "Starter"
            else -> "Inactive"
        }
    }
}

data class StreakComputeResult(
    val streak: UserStreak,
    val unlockedNewDay: Boolean
)

object StreakCalculator {
    private fun dateFormat(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    fun todayDateString(nowMillis: Long = System.currentTimeMillis()): String {
        return dateFormat().format(Date(nowMillis))
    }

    fun yesterdayDateString(nowMillis: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            add(Calendar.DAY_OF_YEAR, -1)
        }
        return dateFormat().format(cal.time)
    }

    fun lastNDates(days: Int = 7, nowMillis: Long = System.currentTimeMillis()): List<String> {
        val fmt = dateFormat()
        return (days - 1 downTo 0).map { offset ->
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMillis
                add(Calendar.DAY_OF_YEAR, -offset)
            }
            fmt.format(cal.time)
        }
    }

    fun shortDayLabel(dateStr: String): String {
        return try {
            val parsed = dateFormat().parse(dateStr) ?: return dateStr.takeLast(2)
            SimpleDateFormat("EEE", Locale.US).format(parsed).take(1)
        } catch (_: Exception) {
            dateStr.takeLast(2)
        }
    }

    fun computeNextStreak(
        existing: UserStreak?,
        userId: String,
        userName: String,
        userEmail: String,
        role: String,
        todayDate: String = todayDateString(),
        yesterdayDate: String = yesterdayDateString(),
        nowMillis: Long = System.currentTimeMillis(),
        incrementStoryRead: Boolean = false
    ): StreakComputeResult {
        val cleanName = userName.trim().ifBlank { existing?.userName?.ifBlank { "Citizen Reader" } ?: "Citizen Reader" }
        val cleanEmail = userEmail.trim().ifBlank { existing?.userEmail.orEmpty() }
        val cleanRole = role.trim().ifBlank { existing?.role?.ifBlank { "READER" } ?: "READER" }

        if (existing == null) {
            val created = UserStreak(
                id = userId,
                userId = userId,
                userName = cleanName,
                userEmail = cleanEmail,
                role = cleanRole,
                currentStreakDays = 1,
                longestStreakDays = 1,
                totalActiveDays = 1,
                todayReadStoriesCount = if (incrementStoryRead) 1 else 0,
                lastActiveDate = todayDate,
                activeDates = listOf(todayDate),
                lastActiveMillis = nowMillis
            )
            return StreakComputeResult(created, unlockedNewDay = true)
        }

        val mergedDates = (existing.activeDates + todayDate).distinct().sorted().takeLast(30)

        return when (existing.lastActiveDate) {
            todayDate -> {
                val safeCurrent = existing.currentStreakDays.coerceAtLeast(1)
                val safeBest = maxOf(existing.longestStreakDays, safeCurrent)
                val safeTotal = maxOf(existing.totalActiveDays, mergedDates.size, 1)
                val updated = existing.copy(
                    id = userId,
                    userId = userId,
                    userName = cleanName,
                    userEmail = cleanEmail,
                    role = cleanRole,
                    currentStreakDays = safeCurrent,
                    longestStreakDays = safeBest,
                    totalActiveDays = safeTotal,
                    todayReadStoriesCount = existing.todayReadStoriesCount + if (incrementStoryRead) 1 else 0,
                    lastActiveDate = todayDate,
                    activeDates = mergedDates,
                    lastActiveMillis = nowMillis
                )
                StreakComputeResult(updated, unlockedNewDay = false)
            }
            yesterdayDate -> {
                val nextCurrent = existing.currentStreakDays.coerceAtLeast(1) + 1
                val nextBest = maxOf(existing.longestStreakDays, nextCurrent)
                val nextTotal = maxOf(existing.totalActiveDays + 1, mergedDates.size)
                val updated = existing.copy(
                    id = userId,
                    userId = userId,
                    userName = cleanName,
                    userEmail = cleanEmail,
                    role = cleanRole,
                    currentStreakDays = nextCurrent,
                    longestStreakDays = nextBest,
                    totalActiveDays = nextTotal,
                    todayReadStoriesCount = if (incrementStoryRead) 1 else 0,
                    lastActiveDate = todayDate,
                    activeDates = mergedDates,
                    lastActiveMillis = nowMillis
                )
                StreakComputeResult(updated, unlockedNewDay = true)
            }
            else -> {
                val nextBest = maxOf(existing.longestStreakDays, 1)
                val nextTotal = maxOf(existing.totalActiveDays + 1, mergedDates.size)
                val updated = existing.copy(
                    id = userId,
                    userId = userId,
                    userName = cleanName,
                    userEmail = cleanEmail,
                    role = cleanRole,
                    currentStreakDays = 1,
                    longestStreakDays = nextBest,
                    totalActiveDays = nextTotal,
                    todayReadStoriesCount = if (incrementStoryRead) 1 else 0,
                    lastActiveDate = todayDate,
                    activeDates = mergedDates,
                    lastActiveMillis = nowMillis
                )
                StreakComputeResult(updated, unlockedNewDay = true)
            }
        }
    }
}
