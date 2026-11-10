package com.example.ui.screens

import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.model.NewsArticle
import com.example.ui.theme.*
import com.example.ui.viewmodel.NewsViewModel
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ScrollingNewsMarquee(
    articles: List<NewsArticle>,
    customMarqueeText: String = "",
    onArticleClick: (NewsArticle) -> Unit
) {
    val tickerItems = articles.filter { it.isBreaking || it.newsType == "SCROLLING_TICKER" || it.newsType == "BREAKING" }
    if (tickerItems.isEmpty() && customMarqueeText.isBlank()) return

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.3f)),
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = BreakingRed
            ) {
                Text(
                    text = "LIVE FLASH",
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            val scrollState = rememberScrollState()

            LaunchedEffect(Unit) {
                while (true) {
                    delay(30)
                    if (scrollState.maxValue > 0) {
                        if (scrollState.value >= scrollState.maxValue) {
                            scrollState.scrollTo(0)
                        } else {
                            scrollState.scrollTo(scrollState.value + 1)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(scrollState, enabled = false),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (customMarqueeText.isNotBlank()) {
                    Row(
                        modifier = Modifier.padding(vertical = 4.dp, horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Campaign,
                            contentDescription = null,
                            tint = PrimaryIndigo,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = customMarqueeText,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                tickerItems.forEach { article ->
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onArticleClick(article) }
                            .padding(vertical = 4.dp, horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.FiberManualRecord,
                            contentDescription = null,
                            tint = BreakingRed,
                            modifier = Modifier.size(8.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "[${article.language.uppercase()}] ${article.title}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = resolveFontFamily(article.fontFamily)),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

fun resolveFontFamily(fontName: String): FontFamily {
    return when (fontName.lowercase()) {
        "kannada", "noto sans kannada", "noto_sans_kannada" -> NotoSansKannadaFamily
        "noto serif kannada", "noto_serif_kannada" -> NotoSerifKannadaFamily
        "anek kannada", "anek_kannada", "anek" -> AnekKannadaFamily
        "hubballi" -> HubballiFamily
        "baloo", "baloo tamma", "baloo_tamma_2" -> BalooTammaFamily
        "poppins" -> PoppinsFamily
        "playfair", "playfair display", "playfair_display" -> PlayfairDisplayFamily
        "roboto_mono", "roboto mono" -> RobotoMonoFamily
        "serif" -> FontFamily.Serif
        "monospace" -> FontFamily.Monospace
        "cursive" -> FontFamily.Cursive
        else -> FontFamily.Default
    }
}
