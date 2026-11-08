package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.example.model.NewsArticle
import com.example.ui.theme.*
import com.example.ui.viewmodel.NewsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArticleEditorDialog(
    article: NewsArticle?,
    viewModel: NewsViewModel,
    onDismiss: () -> Unit,
    onSave: (NewsArticle) -> Unit
) {
    var title by remember { mutableStateOf(article?.title ?: "") }
    var summary by remember { mutableStateOf(article?.summary ?: "") }
    var content by remember { mutableStateOf(article?.content ?: "") }
    var category by remember { mutableStateOf(article?.category ?: "Local") }
    var language by remember { mutableStateOf(article?.language ?: "Kannada") }
    var newsType by remember { mutableStateOf(article?.newsType ?: "FEED") } // "FEED", "BREAKING", "SCROLLING_TICKER"
    var fontFamily by remember { mutableStateOf(article?.fontFamily ?: "Default") } // "Default", "Serif", "Monospace", "Cursive"
    var location by remember { mutableStateOf(article?.location ?: "City Center") }
    var imageUrl by remember { mutableStateOf(article?.imageUrl ?: "https://images.unsplash.com/photo-1504711434969-e33886168f5c?q=80&w=1000&auto=format&fit=crop") }
    var youtubeUrl by remember { mutableStateOf(article?.youtubeUrl ?: "") }
    var isBreaking by remember { mutableStateOf(article?.isBreaking ?: false) }
    var showComments by remember { mutableStateOf(article?.showComments ?: true) }
    var showLikes by remember { mutableStateOf(article?.showLikes ?: true) }
    var showViews by remember { mutableStateOf(article?.showViews ?: true) }

    // Auto-extract thumbnail as user types or pastes YouTube URL
    val autoYoutubeThumb = remember(youtubeUrl) {
        if (youtubeUrl.isNotBlank()) NewsArticle.extractYouTubeThumbnail(youtubeUrl) else ""
    }

    val categories = listOf("Local", "Politics", "Weather", "Culture", "Tech", "Crime", "Sports", "Business")
    val fontStyles = listOf("Default", "Kannada", "Anek Kannada", "Noto Serif Kannada", "Hubballi", "Baloo", "Poppins", "Playfair", "Roboto Mono", "Serif", "Monospace", "Cursive")
    val newsTypes = listOf(
        Triple("FEED", "Feed Story", Icons.Default.Article),
        Triple("BREAKING", "Breaking Flash", Icons.Default.Campaign),
        Triple("SCROLLING_TICKER", "Live Ticker Marquee", Icons.Default.ViewTimeline)
    )

    var showCategoryMenu by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxWidth(0.96f),
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (article == null) "Publish News Report" else "Edit Report",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // News Type Selector (Feed, Breaking, Scrolling Ticker)
                Text("Select Report Type", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    newsTypes.forEach { (typeKey, typeLabel, icon) ->
                        val isSelected = newsType == typeKey
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    newsType = typeKey
                                    if (typeKey == "BREAKING") isBreaking = true
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) PrimaryIndigo.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            border = if (isSelected) BorderStroke(1.5.dp, PrimaryIndigo) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
                        ) {
                            Column(
                                modifier = Modifier.padding(vertical = 10.dp, horizontal = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (isSelected) PrimaryIndigo else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = typeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) PrimaryIndigo else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }

                // Main Language Selection (Kannada, English, Telugu, Hindi)
                Text("Primary Language (ಕನ್ನಡ / English / తెలుగు / हिंदी)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("Kannada", "English", "Telugu", "Hindi").forEach { lang ->
                        val isSelected = language.equals(lang, ignoreCase = true)
                        FilterChip(
                            selected = isSelected,
                            onClick = { language = lang },
                            label = {
                                Text(
                                    when (lang) {
                                        "Kannada" -> "ಕನ್ನಡ"
                                        "Telugu" -> "తెలుగు"
                                        "Hindi" -> "हिंदी"
                                        else -> "English"
                                    },
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            shape = RoundedCornerShape(20.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = SecondaryTeal,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }

                // Custom Typography / Font Family Selection
                Text("Report Typography Style", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    fontStyles.forEach { font ->
                        val isSelected = fontFamily.equals(font, ignoreCase = true)
                        val resolvedFontFamily = when (font.lowercase()) {
                            "kannada", "noto" -> NotoSansKannadaFamily
                            "anek kannada", "anek" -> AnekKannadaFamily
                            "noto serif kannada" -> NotoSerifKannadaFamily
                            "hubballi" -> HubballiFamily
                            "baloo" -> BalooTammaFamily
                            "poppins" -> PoppinsFamily
                            "playfair", "playfair display" -> PlayfairDisplayFamily
                            "roboto_mono", "roboto mono" -> RobotoMonoFamily
                            "serif" -> FontFamily.Serif
                            "monospace" -> FontFamily.Monospace
                            "cursive" -> FontFamily.Cursive
                            else -> FontFamily.Default
                        }
                        FilterChip(
                            selected = isSelected,
                            onClick = { fontFamily = font },
                            label = {
                                Text(
                                    font,
                                    fontFamily = resolvedFontFamily,
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            shape = RoundedCornerShape(16.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = PrimaryIndigo,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Headline Title *") },
                    placeholder = { Text("Enter news headline...") },
                    modifier = Modifier.fillMaxWidth().testTag("dialog_title_input"),
                    shape = RoundedCornerShape(12.dp)
                )

                OutlinedTextField(
                    value = summary,
                    onValueChange = { summary = it },
                    label = { Text("Short Summary / Brief") },
                    placeholder = { Text("1-2 line summary...") },
                    modifier = Modifier.fillMaxWidth().testTag("dialog_summary_input"),
                    shape = RoundedCornerShape(12.dp),
                    maxLines = 2
                )

                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Full Article Content *") },
                    placeholder = { Text("Detailed story, facts, timeline...") },
                    modifier = Modifier.fillMaxWidth().height(130.dp).testTag("dialog_content_input"),
                    shape = RoundedCornerShape(12.dp)
                )

                // YouTube Link Integration with Live Thumbnail Fetching
                OutlinedTextField(
                    value = youtubeUrl,
                    onValueChange = { youtubeUrl = it },
                    label = { Text("YouTube Video Link (Auto-fetches thumbnail)") },
                    placeholder = { Text("https://www.youtube.com/watch?v=... or youtu.be/...") },
                    leadingIcon = {
                        Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = BreakingRed)
                    },
                    modifier = Modifier.fillMaxWidth().testTag("dialog_youtube_input"),
                    shape = RoundedCornerShape(12.dp)
                )

                if (autoYoutubeThumb.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = SecondaryTeal, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("YouTube Thumbnail Auto-Fetched", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(130.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            ) {
                                AsyncImage(
                                    model = autoYoutubeThumb,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(BreakingRed.copy(alpha = 0.9f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White)
                                }
                            }
                        }
                    }
                }

    var isUploading by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        uri?.let {
            isUploading = true
            viewModel.uploadImage(context, it, onSuccess = { url ->
                imageUrl = url
                isUploading = false
            }, onError = {
                isUploading = false
                // Handle error
            })
        }
    }

    // Image URL
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = imageUrl,
            onValueChange = { imageUrl = it },
            label = { Text("Cover Image URL (or upload from gallery)") },
            leadingIcon = {
                Icon(Icons.Default.Image, contentDescription = null, tint = PrimaryIndigo)
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )
        Button(
            onClick = { imagePicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            modifier = Modifier.fillMaxWidth(),
            enabled = !isUploading
        ) {
            if (isUploading) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Uploading...")
            } else {
                Icon(Icons.Default.Upload, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Upload Image from Gallery")
            }
        }
    }

                // Category & Location
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ExposedDropdownMenuBox(
                        expanded = showCategoryMenu,
                        onExpandedChange = { showCategoryMenu = !showCategoryMenu },
                        modifier = Modifier.weight(1f)
                    ) {
                        OutlinedTextField(
                            value = category,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Category") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = showCategoryMenu) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(),
                            shape = RoundedCornerShape(12.dp)
                        )
                        ExposedDropdownMenu(
                            expanded = showCategoryMenu,
                            onDismissRequest = { showCategoryMenu = false }
                        ) {
                            categories.forEach { cat ->
                                DropdownMenuItem(
                                    text = { Text(cat) },
                                    onClick = {
                                        category = cat
                                        showCategoryMenu = false
                                    }
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = location,
                        onValueChange = { location = it },
                        label = { Text("Location") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    )
                }

                // Breaking Toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Mark as Breaking Alert", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                        Text("Displays live pulsing alert banner", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = isBreaking || newsType == "BREAKING",
                        onCheckedChange = {
                            isBreaking = it
                            if (it) newsType = "BREAKING"
                        },
                        modifier = Modifier.testTag("breaking_switch")
                    )
                }

                // Reporter Visibility Controls (Hide / Show Comments, Likes, Views)
                Text("Reporter Privacy & Visibility Controls", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Enable Public Comments", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                            Text("Allow readers to discuss this report", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = showComments, onCheckedChange = { showComments = it })
                    }

                    Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Display Like Counts", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                            Text("Show public reaction counts", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = showLikes, onCheckedChange = { showLikes = it })
                    }

                    Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Display View Counts", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                            Text("Show readership view statistics", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = showViews, onCheckedChange = { showViews = it })
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (title.isNotBlank() && content.isNotBlank()) {
                        val finalThumb = if (autoYoutubeThumb.isNotBlank()) autoYoutubeThumb else imageUrl
                        val newObj = article?.copy(
                            title = title,
                            summary = summary,
                            content = content,
                            category = category,
                            language = language,
                            newsType = newsType,
                            fontFamily = fontFamily,
                            location = location,
                            imageUrl = imageUrl,
                            youtubeUrl = youtubeUrl,
                            youtubeThumbnailUrl = finalThumb,
                            isBreaking = isBreaking || newsType == "BREAKING",
                            showComments = showComments,
                            showLikes = showLikes,
                            showViews = showViews
                        ) ?: NewsArticle(
                            title = title,
                            summary = summary,
                            content = content,
                            category = category,
                            language = language,
                            newsType = newsType,
                            fontFamily = fontFamily,
                            location = location,
                            imageUrl = imageUrl,
                            youtubeUrl = youtubeUrl,
                            youtubeThumbnailUrl = finalThumb,
                            isBreaking = isBreaking || newsType == "BREAKING",
                            showComments = showComments,
                            showLikes = showLikes,
                            showViews = showViews
                        )
                        onSave(newObj)
                    }
                },
                modifier = Modifier.testTag("save_article_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Publish, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (article == null) "Publish Report" else "Save Changes")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
