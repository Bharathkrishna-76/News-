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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
    onSave: (NewsArticle, () -> Unit) -> Unit
) {
    val context = LocalContext.current
    val editKey = article?.id ?: "__new__"
    var title by remember(editKey) { mutableStateOf(article?.title ?: "") }
    var summary by remember(editKey) { mutableStateOf(article?.summary ?: "") }
    var content by remember(editKey) { mutableStateOf(article?.content ?: "") }
    var category by remember(editKey) { mutableStateOf(article?.category ?: "Local") }
    var language by remember(editKey) { mutableStateOf(article?.language ?: "Kannada") }
    var newsType by remember(editKey) { mutableStateOf(article?.newsType ?: "FEED") } // "FEED", "BREAKING", "SCROLLING_TICKER"
    var fontFamily by remember(editKey) { mutableStateOf(article?.fontFamily ?: "Default") }
    var location by remember(editKey) { mutableStateOf(article?.location ?: "City Center") }
    var imageUrl by remember(editKey) { mutableStateOf(article?.imageUrl ?: "") }
    var youtubeUrl by remember(editKey) { mutableStateOf(article?.youtubeUrl ?: "") }
    var isBreaking by remember(editKey) { mutableStateOf(article?.isBreaking ?: false) }
    var showComments by remember(editKey) { mutableStateOf(article?.showComments ?: true) }
    var showLikes by remember(editKey) { mutableStateOf(article?.showLikes ?: true) }
    var showViews by remember(editKey) { mutableStateOf(article?.showViews ?: true) }
    var isUploading by remember(editKey) { mutableStateOf(false) }
    var isPublishing by remember(editKey) { mutableStateOf(false) }
    var titleError by remember(editKey) { mutableStateOf(false) }
    var contentError by remember(editKey) { mutableStateOf(false) }
    var youtubeError by remember(editKey) { mutableStateOf<String?>(null) }
    var imageUrlError by remember(editKey) { mutableStateOf<String?>(null) }

    // Normalize & auto-extract thumbnail as user types or pastes YouTube URL
    val normalizedYoutubePreview = remember(youtubeUrl) {
        if (youtubeUrl.isNotBlank()) com.example.util.SecurityHelper.normalizeHttpsYoutubeUrl(youtubeUrl) else null
    }
    val autoYoutubeThumb = remember(normalizedYoutubePreview) {
        if (!normalizedYoutubePreview.isNullOrBlank()) NewsArticle.extractYouTubeThumbnail(normalizedYoutubePreview) else ""
    }

    val categories = listOf("Local", "Politics", "Weather", "Culture", "Tech", "Crime", "Sports", "Business")
    val uploadedCustomFonts by viewModel.customFonts.collectAsState()
    val builtInFontStyles = listOf("Default", "Kannada", "Anek Kannada", "Noto Serif Kannada", "Hubballi", "Baloo", "Poppins", "Playfair", "Roboto Mono", "Serif", "Monospace", "Cursive")
    val customFontNames = uploadedCustomFonts.map { it.name }.filter { name ->
        builtInFontStyles.none { it.equals(name, ignoreCase = true) }
    }
    val fontStyles = customFontNames + builtInFontStyles
    val newsTypes = listOf(
        Triple("FEED", "Feed Story", Icons.Default.Article),
        Triple("BREAKING", "Breaking Flash", Icons.Default.Campaign),
        Triple("SCROLLING_TICKER", "Live Ticker Marquee", Icons.Default.ViewTimeline)
    )

    var showCategoryMenu by remember { mutableStateOf(false) }
    var showLocationMenu by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier
            .safeDrawingPadding()
            .imePadding()
            .fillMaxWidth(0.95f)
            .widthIn(max = 640.dp),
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
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }
        },
        text = {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val maxScrollHeight = if (maxWidth < 400.dp) 420.dp else 560.dp
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxScrollHeight)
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
                                    isBreaking = (typeKey == "BREAKING")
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
                                    color = if (isSelected) PrimaryIndigo else MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Main Language Selection (Kannada, English, Telugu, Hindi)
                Text("Primary Language (ಕನ್ನಡ / English / తెలుగు / हिंदी)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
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
                        val isUploadedCustom = customFontNames.any { it.equals(font, ignoreCase = true) }
                        val resolvedFontFamily = if (font.equals("Default", ignoreCase = true)) {
                            FontFamily.Default
                        } else {
                            com.example.util.CustomFontManager.resolveFontFamily(font, fallbackGlobalFont = "Default")
                        }
                        FilterChip(
                            selected = isSelected,
                            onClick = { fontFamily = font },
                            leadingIcon = if (isUploadedCustom) {
                                {
                                    Icon(
                                        Icons.Default.AutoAwesome,
                                        contentDescription = "Custom Font",
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            } else null,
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
                    onValueChange = { 
                        title = it.take(300)
                        if (it.isNotBlank()) titleError = false
                    },
                    label = { Text("Headline Title *") },
                    placeholder = { Text("Enter news headline...") },
                    isError = titleError,
                    supportingText = if (titleError) {
                        { Text("Headline title is required to publish.", color = MaterialTheme.colorScheme.error) }
                    } else null,
                    modifier = Modifier.fillMaxWidth().testTag("dialog_title_input"),
                    shape = RoundedCornerShape(12.dp)
                )

                OutlinedTextField(
                    value = summary,
                    onValueChange = { summary = it.take(1000) },
                    label = { Text("Short Summary / Brief") },
                    placeholder = { Text("1-2 line summary...") },
                    modifier = Modifier.fillMaxWidth().testTag("dialog_summary_input"),
                    shape = RoundedCornerShape(12.dp),
                    maxLines = 2
                )

                OutlinedTextField(
                    value = content,
                    onValueChange = { 
                        content = it.take(25000)
                        if (it.isNotBlank()) contentError = false
                    },
                    label = { Text("Full Article Content *") },
                    placeholder = { Text("Detailed story, facts, timeline...") },
                    isError = contentError,
                    supportingText = if (contentError) {
                        { Text("Article content cannot be empty.", color = MaterialTheme.colorScheme.error) }
                    } else null,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).testTag("dialog_content_input"),
                    shape = RoundedCornerShape(12.dp)
                )

                // YouTube Link Integration with Live Thumbnail Fetching & Validation
                OutlinedTextField(
                    value = youtubeUrl,
                    onValueChange = {
                        youtubeUrl = it.take(500)
                        youtubeError = null
                    },
                    label = { Text("YouTube Video Link (Auto-fetches thumbnail)") },
                    placeholder = { Text("https://www.youtube.com/watch?v=... or youtu.be/...") },
                    leadingIcon = {
                        Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = BreakingRed)
                    },
                    isError = youtubeError != null,
                    supportingText = youtubeError?.let { err ->
                        { Text(err, color = MaterialTheme.colorScheme.error) }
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
                                    .aspectRatio(16f / 9f)
                                    .heightIn(min = 120.dp, max = 220.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            ) {
                                CityVoiceImage(
                                    source = autoYoutubeThumb,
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

                val imagePicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.PickVisualMedia()
                ) { uri: Uri? ->
                    uri?.let { pickedUri ->
                        isUploading = true
                        viewModel.uploadImage(context, pickedUri, onSuccess = { url ->
                            imageUrl = url
                            isUploading = false
                            android.widget.Toast.makeText(context, "Cover photo attached successfully", android.widget.Toast.LENGTH_SHORT).show()
                        }, onError = { err ->
                            isUploading = false
                            android.widget.Toast.makeText(
                                context,
                                err.ifBlank { "Could not process selected photo. Please try another image." },
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        })
                    }
                }

                // Dedicated Cover Image Card with Live Preview
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Image, contentDescription = null, tint = PrimaryIndigo, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Article Cover Photo", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                            }
                            if (imageUrl.isNotBlank()) {
                                TextButton(
                                    onClick = { imageUrl = "" },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Clear", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Remove", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }

                        // Real-time Preview Area
                        if (imageUrl.isNotBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 9f)
                                    .heightIn(min = 140.dp, max = 240.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.Black.copy(alpha = 0.05f))
                            ) {
                                CityVoiceImage(
                                    source = imageUrl,
                                    contentDescription = "Cover photo preview",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                val sizeText = remember(imageUrl) {
                                    com.example.util.ImageStorageHelper.getFileSizeDescription(imageUrl)
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = Color.Black.copy(alpha = 0.75f),
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(8.dp)
                                ) {
                                    Text(
                                        text = if (sizeText.isNotBlank()) "⚡ Optimized: $sizeText (Spark Friendly)" else "Cover Preview Ready",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Button(
                            onClick = {
                                imagePicker.launch(
                                    androidx.activity.result.PickVisualMediaRequest(
                                        ActivityResultContracts.PickVisualMedia.ImageOnly
                                    )
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !isUploading,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo)
                        ) {
                            if (isUploading) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Processing Image...", fontSize = 13.sp)
                            } else {
                                Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(if (imageUrl.isBlank()) "Select from Gallery" else "Change Gallery Photo", fontSize = 13.sp)
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedTextField(
                            value = if (imageUrl.startsWith("data:image")) "" else imageUrl,
                            onValueChange = {
                                imageUrl = it.take(1000)
                                imageUrlError = null
                            },
                            label = { Text("Or Paste Image Web URL", fontSize = 11.sp) },
                            placeholder = {
                                Text(
                                    if (imageUrl.startsWith("data:image")) "Gallery photo attached (cloud-synced) • Paste URL to replace"
                                    else "https://images.unsplash.com/...",
                                    fontSize = 11.sp
                                )
                            },
                            isError = imageUrlError != null,
                            supportingText = imageUrlError?.let { err ->
                                { Text(err, color = MaterialTheme.colorScheme.error) }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                // Category & Location (stack vertically on narrow widths)
                val categoryDropdown: @Composable (Modifier) -> Unit = { dropdownModifier ->
                    ExposedDropdownMenuBox(
                        expanded = showCategoryMenu,
                        onExpandedChange = { showCategoryMenu = !showCategoryMenu },
                        modifier = dropdownModifier
                    ) {
                        OutlinedTextField(
                            value = category,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Category") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = showCategoryMenu) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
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
                }
                val locationDropdown: @Composable (Modifier) -> Unit = { dropdownModifier ->
                    ExposedDropdownMenuBox(
                        expanded = showLocationMenu,
                        onExpandedChange = { showLocationMenu = !showLocationMenu },
                        modifier = dropdownModifier
                    ) {
                        OutlinedTextField(
                            value = location,
                            onValueChange = {
                                location = it.take(120)
                                showLocationMenu = true
                            },
                            label = { Text("District") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = showLocationMenu) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )
                        val filteredDistricts = remember(location) {
                            if (location.isBlank()) KARNATAKA_DISTRICTS
                            else KARNATAKA_DISTRICTS.filter { it.contains(location, ignoreCase = true) }
                        }
                        ExposedDropdownMenu(
                            expanded = showLocationMenu,
                            onDismissRequest = { showLocationMenu = false },
                            modifier = Modifier.heightIn(max = 240.dp)
                        ) {
                            filteredDistricts.forEach { dist ->
                                DropdownMenuItem(
                                    text = { Text(dist) },
                                    onClick = {
                                        location = dist
                                        showLocationMenu = false
                                    }
                                )
                            }
                        }
                    }
                }

                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    if (maxWidth < 360.dp) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            categoryDropdown(Modifier.fillMaxWidth())
                            locationDropdown(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            categoryDropdown(Modifier.weight(1f))
                            locationDropdown(Modifier.weight(1f))
                        }
                    }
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
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Mark as Breaking Alert", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                        Text("Displays live pulsing alert banner", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = isBreaking || newsType == "BREAKING",
                        onCheckedChange = { enabled ->
                            isBreaking = enabled
                            if (enabled) {
                                newsType = "BREAKING"
                            } else if (newsType == "BREAKING") {
                                newsType = "FEED"
                            }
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
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Enable Public Comments", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                            Text("Allow readers to discuss this report", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = showComments, onCheckedChange = { showComments = it })
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Display Like Counts", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                            Text("Show public reaction counts", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = showLikes, onCheckedChange = { showLikes = it })
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Display View Counts", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                            Text("Show readership view statistics", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = showViews, onCheckedChange = { showViews = it })
                    }
                }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedTitle = title.trim()
                    val trimmedContent = content.trim()
                    val trimmedYoutube = youtubeUrl.trim()
                    val trimmedImage = imageUrl.trim()

                    if (trimmedTitle.isBlank()) {
                        titleError = true
                        android.widget.Toast.makeText(context, "Please enter a headline title", android.widget.Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    if (trimmedContent.isBlank()) {
                        contentError = true
                        android.widget.Toast.makeText(context, "Please enter article content", android.widget.Toast.LENGTH_SHORT).show()
                        return@Button
                    }

                    val normalizedYoutube = if (trimmedYoutube.isNotBlank()) {
                        val safe = com.example.util.SecurityHelper.normalizeHttpsYoutubeUrl(trimmedYoutube)
                        if (safe == null) {
                            youtubeError = "Enter a valid YouTube link (youtube.com or youtu.be)."
                            android.widget.Toast.makeText(context, "Please enter a valid YouTube link or leave it blank", android.widget.Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        safe
                    } else {
                        ""
                    }

                    if (trimmedImage.isNotBlank() &&
                        !trimmedImage.startsWith("data:image/") &&
                        !trimmedImage.startsWith("content://") &&
                        !trimmedImage.startsWith("file://") &&
                        !trimmedImage.startsWith("/") &&
                        !com.example.util.SecurityHelper.isSafeRemoteHttpsUrl(trimmedImage)
                    ) {
                        imageUrlError = "Image URL must be a valid https:// address."
                        android.widget.Toast.makeText(context, "Cover image web URL must start with https://", android.widget.Toast.LENGTH_SHORT).show()
                        return@Button
                    }

                    isPublishing = true
                    val currentAuthor = viewModel.currentUserProfile.value?.displayName?.ifBlank { "CityVoice Reporter" } ?: "CityVoice Reporter"
                    val finalThumb = if (normalizedYoutube.isNotBlank()) NewsArticle.extractYouTubeThumbnail(normalizedYoutube) else ""
                    val newObj = article?.copy(
                        title = trimmedTitle,
                        summary = summary.trim(),
                        content = trimmedContent,
                        authorName = if (article.authorName.isNotBlank()) article.authorName else currentAuthor,
                        category = category,
                        language = language,
                        newsType = newsType,
                        fontFamily = fontFamily,
                        location = location.trim().ifBlank { "City Center" }.take(120),
                        imageUrl = trimmedImage,
                        youtubeUrl = normalizedYoutube,
                        youtubeThumbnailUrl = finalThumb,
                        isBreaking = isBreaking || newsType == "BREAKING",
                        showComments = showComments,
                        showLikes = showLikes,
                        showViews = showViews
                    ) ?: NewsArticle(
                        title = trimmedTitle,
                        summary = summary.trim(),
                        content = trimmedContent,
                        authorName = currentAuthor,
                        category = category,
                        language = language,
                        newsType = newsType,
                        fontFamily = fontFamily,
                        location = location.trim().ifBlank { "City Center" }.take(120),
                        imageUrl = trimmedImage,
                        youtubeUrl = normalizedYoutube,
                        youtubeThumbnailUrl = finalThumb,
                        isBreaking = isBreaking || newsType == "BREAKING",
                        showComments = showComments,
                        showLikes = showLikes,
                        showViews = showViews,
                        clientTimestampMillis = System.currentTimeMillis()
                    )
                    onSave(newObj) {
                        isPublishing = false
                    }
                },
                modifier = Modifier.testTag("save_article_button"),
                shape = RoundedCornerShape(12.dp),
                enabled = !isPublishing && !isUploading
            ) {
                if (isPublishing) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp)
                } else if (isUploading) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Uploading Photo...")
                } else {
                    Icon(Icons.Default.Publish, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (article == null) "Publish Report" else "Save Changes")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
