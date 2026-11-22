package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.model.AppConfig
import com.example.model.ArticleComment
import com.example.model.NewsArticle
import com.example.model.UserProfile
import com.example.model.UserRole
import com.example.ui.theme.*
import com.example.ui.viewmodel.NewsViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminReportsScreen(
    viewModel: NewsViewModel,
    onBack: () -> Unit,
    onSignOut: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember { androidx.credentials.CredentialManager.create(context) }
    val clipboardManager = LocalClipboardManager.current
    val articles by viewModel.articles.collectAsState()
    val reporters by viewModel.reportersList.collectAsState()
    val allComments by viewModel.allComments.collectAsState()
    val watchTimeLogs by viewModel.watchTimeLogs.collectAsState()
    val allUserStreaks by viewModel.allUserStreaks.collectAsState()
    val appConfig by viewModel.appConfig.collectAsState()
    val customFonts by viewModel.customFonts.collectAsState()
    val currentUserProfile by viewModel.currentUserProfile.collectAsState()
    val currentUser by viewModel.currentUser.collectAsState()

    val invitationAppLink = appConfig.resolvedUpdateApkUrl()

    // Admin vs Reporter role check - ONLY echo.cloud76 is Admin
    val isAdmin = currentUser?.email.equals("echo.cloud76@gmail.com", ignoreCase = true)
    val isDeactivated = currentUserProfile != null && !currentUserProfile!!.isActive && !isAdmin
    val isExpired = currentUserProfile != null && currentUserProfile!!.isLicenseExpired && !isAdmin
    val isUnauthorizedReader = currentUserProfile != null && currentUserProfile!!.isReader && !isAdmin

    var selectedAdminTab by remember { mutableIntStateOf(0) } // 0: Reports, 1: Reporters, 2: Comments, 3: App Branding
    var showAddDialog by remember { mutableStateOf(false) }
    var showInviteDialog by remember { mutableStateOf(false) }
    var activeInviteProfile by remember { mutableStateOf<UserProfile?>(null) }
    var editingArticle by remember { mutableStateOf<NewsArticle?>(null) }
    var renewingReporter by remember { mutableStateOf<UserProfile?>(null) }
    var showPublishSuccessDialog by remember { mutableStateOf(false) }
    var publishedArticleTitle by remember { mutableStateOf("") }
    var snackbarMessage by remember { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let {
            snackbarHostState.showSnackbar(it)
            snackbarMessage = null
        }
    }

    fun getDynamicInviteLink(profile: UserProfile): String {
        return profile.buildDirectLink(invitationAppLink)
    }

    fun launchMailIntent(profile: UserProfile) {
        val directInviteLink = getDynamicInviteLink(profile)
        val downloadStep = if (invitationAppLink.isNotBlank()) {
            "🔗 Step 1: Download & Install App\n$invitationAppLink\n\n🔑 Step 2: Instant Activation Link (Tap after installing app):\n$directInviteLink"
        } else {
            "🔑 Instant Activation Link (Tap after installing CityVoice):\n$directInviteLink"
        }
        val mailText = """
            Hello ${profile.displayName},

            You have been assigned the role of ${profile.role} with ${profile.licenseDays} days of validity on CityVoice.

            $downloadStep

            Instructions:
            1. Open CityVoice and tap the Activation Link or sign in with Google using '${profile.email}'.
            2. Your assigned role (${profile.role}) will be automatically authenticated via Firebase.

            Note: Access is strictly restricted to invited members only.

            Regards,
            CityVoice Newsroom Administration
        """.trimIndent()

        val mailIntent = Intent(Intent.ACTION_SEND).apply {
            type = "message/rfc822"
            putExtra(Intent.EXTRA_EMAIL, arrayOf(profile.email))
            putExtra(Intent.EXTRA_SUBJECT, "CityVoice: ${profile.role} Invitation & Direct Activation Link")
            putExtra(Intent.EXTRA_TEXT, mailText)
        }
        try {
            context.startActivity(Intent.createChooser(mailIntent, "Send Invitation via"))
        } catch (e: Exception) {
            clipboardManager.setText(AnnotatedString(mailText))
            snackbarMessage = "Invitation text copied to clipboard!"
        }
    }

    fun shareLinkViaApps(profile: UserProfile) {
        val directInviteLink = getDynamicInviteLink(profile)
        val downloadLine = if (invitationAppLink.isNotBlank()) "\n📥 1. Download App:\n$invitationAppLink\n" else ""
        val shareText = """
            📰 CityVoice Newsroom Invitation: ${profile.role}
            Hello ${profile.displayName}, you have been assigned ${profile.role} access (${profile.licenseDays} Days)!
            $downloadLine

            🚀 2. Activation Link:
            $directInviteLink

            Sign in with Google using ${profile.email} to start publishing.
        """.trimIndent()

        val sendIntent = Intent().apply {
            action = Intent.ACTION_SEND
            putExtra(Intent.EXTRA_TEXT, shareText)
            type = "text/plain"
        }
        try {
            context.startActivity(Intent.createChooser(sendIntent, "Share Invitation Link via"))
        } catch (e: Exception) {
            clipboardManager.setText(AnnotatedString(shareText))
            snackbarMessage = "Invitation link copied to clipboard!"
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isAdmin) PrimaryIndigo else SecondaryTeal),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isAdmin) Icons.Default.AdminPanelSettings else Icons.Default.EditNote,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (isAdmin) "${appConfig.appName} Portal" else "${appConfig.appName} Studio",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Badge(
                                    containerColor = if (isAdmin) PrimaryIndigo.copy(alpha = 0.2f) else SecondaryTeal.copy(alpha = 0.2f)
                                ) {
                                    Text(
                                        text = if (isAdmin) "ADMIN" else "REPORTER",
                                        color = if (isAdmin) PrimaryIndigo else SecondaryTeal,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 9.sp,
                                        modifier = Modifier.padding(horizontal = 4.dp)
                                    )
                                }
                            }
                            Text(
                                text = currentUser?.email ?: "Signed In User",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("admin_feed_back_button")) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            viewModel.detachObserversBeforeSignOut()
                            com.example.util.GoogleSignInHelper.signOutAsync(credentialManager, scope) {
                                onSignOut()
                            }
                        },
                        modifier = Modifier.testTag("sign_out_button")
                    ) {
                        Icon(Icons.Default.Logout, contentDescription = "Sign Out", tint = MaterialTheme.colorScheme.error)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        },
        floatingActionButton = {
            if (!isDeactivated && !isExpired && !isUnauthorizedReader && selectedAdminTab == 0) {
                ExtendedFloatingActionButton(
                    onClick = { showAddDialog = true },
                    containerColor = PrimaryIndigo,
                    contentColor = Color.White,
                    modifier = Modifier.testTag("add_article_fab"),
                    icon = { Icon(Icons.Default.Add, contentDescription = null) },
                    text = { Text("Publish News", fontWeight = FontWeight.Bold) }
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
        ) {
            when {
                currentUserProfile == null && !isAdmin -> {
                    // Verifying credentials...
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = PrimaryIndigo)
                            Spacer(modifier = Modifier.height(16.dp))
                            Text("Verifying Security Credentials...", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                isExpired -> {
                    // Reporter License Expired View
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Card(
                            modifier = Modifier.padding(24.dp),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f))
                        ) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(Icons.Default.HourglassDisabled, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(54.dp))
                                Spacer(modifier = Modifier.height(16.dp))
                                Text("Reporter License Expired", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    "Your reporter publishing license period has expired. You cannot publish or edit news reports until the Newsroom Administrator renews your validity days.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(20.dp))
                                Button(
                                    onClick = { 
                                        viewModel.detachObserversBeforeSignOut()
                                        com.example.util.GoogleSignInHelper.signOutAsync(credentialManager, scope) {
                                            onSignOut()
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                                ) {
                                    Text("Sign Out")
                                }
                            }
                        }
                    }
                }
                isDeactivated || isUnauthorizedReader -> {
                    // Blocked reporter view
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Card(
                            modifier = Modifier.padding(24.dp),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f))
                        ) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(Icons.Default.GppBad, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(54.dp))
                                Spacer(modifier = Modifier.height(16.dp))
                                Text("Access Denied", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    "Your Google account has not been whitelisted by the Newsroom Administrator. Access to editorial tools is strictly restricted to verified members.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(20.dp))
                                Button(onClick = { 
                                    viewModel.detachObserversBeforeSignOut()
                                    com.example.util.GoogleSignInHelper.signOutAsync(credentialManager, scope) {
                                        onSignOut()
                                    }
                                }) {
                                    Text("Exit Portal")
                                }
                            }
                        }
                    }
                }
                else -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                    // Navigation Tabs
                    if (isAdmin) {
                        ScrollableTabRow(
                            selectedTabIndex = selectedAdminTab.coerceAtMost(5),
                            edgePadding = 8.dp,
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = PrimaryIndigo
                        ) {
                            Tab(
                                selected = selectedAdminTab == 0,
                                onClick = { selectedAdminTab = 0 },
                                text = { Text("News (${articles.size})", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) },
                                icon = { Icon(Icons.Default.Article, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            )
                            Tab(
                                selected = selectedAdminTab == 1,
                                onClick = { selectedAdminTab = 1 },
                                text = { Text("Reporters", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) },
                                icon = { Icon(Icons.Default.People, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            )
                            Tab(
                                selected = selectedAdminTab == 2,
                                onClick = { selectedAdminTab = 2 },
                                text = { Text("Feedback (${allComments.size})", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) },
                                icon = { Icon(Icons.Default.QuestionAnswer, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            )
                            Tab(
                                selected = selectedAdminTab == 3,
                                onClick = { selectedAdminTab = 3 },
                                text = { Text("Watch Time", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) },
                                icon = { Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            )
                            Tab(
                                selected = selectedAdminTab == 4,
                                onClick = { selectedAdminTab = 4 },
                                text = { Text("Streaks (${allUserStreaks.size})", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) },
                                icon = { Icon(Icons.Default.LocalFireDepartment, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            )
                            Tab(
                                selected = selectedAdminTab == 5,
                                onClick = { selectedAdminTab = 5 },
                                text = { Text("Branding", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) },
                                icon = { Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            )
                        }
                    } else {
                        // Reporter view tabs: News, Comments & Watch Time
                        TabRow(
                            selectedTabIndex = selectedAdminTab.coerceAtMost(2),
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = PrimaryIndigo
                        ) {
                            Tab(
                                selected = selectedAdminTab == 0,
                                onClick = { selectedAdminTab = 0 },
                                text = { Text("My News", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) },
                                icon = { Icon(Icons.Default.Article, contentDescription = null, modifier = Modifier.size(17.dp)) }
                            )
                            Tab(
                                selected = selectedAdminTab == 1,
                                onClick = { selectedAdminTab = 1 },
                                text = { Text("Feedback (${allComments.size})", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) },
                                icon = { Icon(Icons.Default.QuestionAnswer, contentDescription = null, modifier = Modifier.size(17.dp)) }
                            )
                            Tab(
                                selected = selectedAdminTab == 2,
                                onClick = { selectedAdminTab = 2 },
                                text = { Text("Watch Time", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) },
                                icon = { Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(17.dp)) }
                            )
                        }
                    }

                    // Content View
                    if (isAdmin) {
                        when (selectedAdminTab) {
                            0 -> AdminReportsListTab(
                                articles = articles,
                                comments = allComments,
                                onRefresh = { viewModel.refreshArticles() },
                                onEdit = { editingArticle = it },
                                onDelete = {
                                    viewModel.deleteArticle(
                                        it.id,
                                        onSuccess = { snackbarMessage = "Report deleted successfully" },
                                        onError = { err -> snackbarMessage = err }
                                    )
                                },
                                onAddNew = { showAddDialog = true }
                            )
                            1 -> AdminReportersManagementTab(
                                reporters = reporters,
                                onRefresh = { viewModel.refreshReporters() },
                                onInviteClick = { showInviteDialog = true },
                                onShareInvite = { profile -> activeInviteProfile = profile },
                                onToggleStatus = { user, isActive ->
                                    viewModel.toggleReporterStatus(
                                        user.id,
                                        isActive,
                                        onSuccess = {
                                            val msg = if (isActive) "✅ Account Activated for ${user.displayName.ifBlank { "Reporter" }}" else "🚫 Account Suspended for ${user.displayName.ifBlank { "Reporter" }}"
                                            snackbarMessage = msg
                                            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                                        },
                                        onError = {
                                            snackbarMessage = it
                                            android.widget.Toast.makeText(context, "Error: $it", android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                },
                                onPromoteAdmin = { user ->
                                    viewModel.updateReporterRole(
                                        user.id,
                                        UserRole.ADMIN.name,
                                        onSuccess = {
                                            val msg = "⭐ ${user.displayName.ifBlank { "User" }} promoted to Administrator"
                                            snackbarMessage = msg
                                            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                                        },
                                        onError = {
                                            snackbarMessage = it
                                            android.widget.Toast.makeText(context, "Error: $it", android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                },
                                onRenewLicense = { user ->
                                    renewingReporter = user
                                },
                                onDeleteReporter = { user ->
                                    viewModel.deleteReporter(
                                        user.id,
                                        onSuccess = {
                                            val msg = "🗑️ ${user.displayName.ifBlank { "Reporter" }} deleted. Access revoked."
                                            snackbarMessage = msg
                                            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                                        },
                                        onError = {
                                            snackbarMessage = it
                                            android.widget.Toast.makeText(context, "Error: $it", android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                }
                            )
                            2 -> AdminCommentsModerationTab(
                                comments = allComments,
                                onDeleteComment = { commentId ->
                                    viewModel.deleteComment(
                                        commentId,
                                        onSuccess = {
                                            val msg = "🗑️ Comment removed successfully"
                                            snackbarMessage = msg
                                            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                                        },
                                        onError = {
                                            snackbarMessage = it
                                            android.widget.Toast.makeText(context, "Error: $it", android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                }
                            )
                            3 -> WatchTimeAnalyticsTab(
                                watchLogs = watchTimeLogs,
                                articles = articles,
                                comments = allComments,
                                isAdmin = true,
                                currentUserDisplayName = currentUserProfile?.displayName ?: "",
                                onRefresh = { viewModel.refreshWatchTimeLogs() }
                            )
                            4 -> AdminStreaksDashboardTab(
                                streaks = allUserStreaks,
                                onRefresh = { viewModel.refreshUserStreaks() }
                            )
                            5 -> AdminAppConfigTab(
                                appConfig = appConfig,
                                customFonts = customFonts,
                                onUploadImage = { uri, onUploaded, onError ->
                                    viewModel.uploadImage(
                                        context,
                                        uri,
                                        onSuccess = { uploadedUrl ->
                                            onUploaded(uploadedUrl)
                                            snackbarMessage = "Logo image uploaded to Firebase!"
                                        },
                                        onError = { err ->
                                            onError(err)
                                            snackbarMessage = "Logo upload error: $err"
                                        }
                                    )
                                },
                                onUploadCustomFont = { uri, displayName, onSuccess, onError ->
                                    viewModel.uploadCustomFont(
                                        context = context,
                                        uri = uri,
                                        displayName = displayName,
                                        onSuccess = { saved ->
                                            snackbarMessage = "✅ Custom font '${saved.name}' uploaded & synced!"
                                            onSuccess(saved)
                                        },
                                        onError = { err ->
                                            snackbarMessage = "❌ Font upload failed: $err"
                                            onError(err)
                                        }
                                    )
                                },
                                onDeleteCustomFont = { fontItem, onSuccess, onError ->
                                    viewModel.deleteCustomFont(
                                        fontItem = fontItem,
                                        onSuccess = {
                                            snackbarMessage = "🗑️ Custom font '${fontItem.name}' deleted."
                                            onSuccess()
                                        },
                                        onError = { err ->
                                            snackbarMessage = "❌ Delete failed: $err"
                                            onError(err)
                                        }
                                    )
                                },
                                onSaveConfig = { updatedConfig ->
                                    viewModel.updateAppConfig(
                                        updatedConfig,
                                        onSuccess = {
                                            if (updatedConfig.isAppSuspended) {
                                                try {
                                                    com.example.util.AppNotificationHelper.showSuspensionNotification(
                                                        context,
                                                        true,
                                                        updatedConfig.suspensionMessage
                                                    )
                                                } catch (_: Exception) {}
                                                snackbarMessage = "⛔ App Suspended: Killswitch broadcasted to all mobile devices!"
                                                android.widget.Toast.makeText(context, "⛔ App Suspended: Killswitch broadcasted to all mobile devices!", android.widget.Toast.LENGTH_LONG).show()
                                            } else if (updatedConfig.updateBroadcastActive) {
                                                snackbarMessage = "🚀 Update v${updatedConfig.latestVersion} broadcasted to all users!"
                                                android.widget.Toast.makeText(context, "🚀 Update v${updatedConfig.latestVersion} broadcasted to all users!", android.widget.Toast.LENGTH_LONG).show()
                                            } else {
                                                snackbarMessage = "✅ Settings synced to Firebase!"
                                                android.widget.Toast.makeText(context, "✅ Settings saved & synced!", android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        onError = {
                                            snackbarMessage = "❌ Sync Failed: $it"
                                            android.widget.Toast.makeText(context, "❌ Broadcast failed: $it", android.widget.Toast.LENGTH_LONG).show()
                                        }
                                    )
                                }
                            )
                        }
                    } else {
                        when (selectedAdminTab) {
                            0 -> Column(modifier = Modifier.fillMaxSize()) {
                                // License Validity Banner for Reporter
                                currentUserProfile?.let { prof ->
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 8.dp),
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (prof.isLicenseExpired) Color.Red.copy(alpha = 0.1f)
                                                else if (prof.daysRemaining <= 7) AccentAmber.copy(alpha = 0.12f)
                                                else SecondaryTeal.copy(alpha = 0.08f),
                                        border = BorderStroke(
                                            1.dp,
                                            if (prof.isLicenseExpired) Color.Red.copy(alpha = 0.4f)
                                            else if (prof.daysRemaining <= 7) AccentAmber.copy(alpha = 0.5f)
                                            else SecondaryTeal.copy(alpha = 0.3f)
                                        )
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(
                                                        imageVector = if (prof.isLicenseExpired) Icons.Default.HourglassDisabled
                                                                      else if (prof.daysRemaining <= 7) Icons.Default.Warning
                                                                      else Icons.Default.HourglassTop,
                                                        contentDescription = null,
                                                        tint = if (prof.isLicenseExpired) Color.Red
                                                               else if (prof.daysRemaining <= 7) AccentAmber
                                                               else SecondaryTeal,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text(
                                                        text = "REPORTER EDITORIAL LICENSE",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                Surface(
                                                    shape = RoundedCornerShape(20.dp),
                                                    color = if (prof.isLicenseExpired) Color.Red
                                                            else if (prof.daysRemaining <= 7) AccentAmber
                                                            else SecondaryTeal
                                                ) {
                                                    Text(
                                                        text = if (prof.isLicenseExpired) "EXPIRED (0 DAYS)"
                                                               else "${prof.daysRemaining} DAYS REMAINING",
                                                        color = Color.White,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 11.sp,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text(
                                                text = if (prof.isLicenseExpired) "⛔ License expired: Login & publishing are restricted. Contact administrator to renew."
                                                       else if (prof.daysRemaining <= 7) "⚠️ Renewal Notice: Only ${prof.daysRemaining} days left! Please contact Administrator (echo.cloud76@gmail.com) to renew."
                                                       else "✅ Active Reporter License: You have full permission to author & publish stories on ${appConfig.appName}.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (prof.isLicenseExpired) Color.Red else MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }

                                AdminReportsListTab(
                                    articles = articles,
                                    comments = allComments,
                                    onRefresh = { viewModel.refreshArticles() },
                                    onEdit = { editingArticle = it },
                                    onDelete = {
                                        viewModel.deleteArticle(
                                            it.id,
                                            onSuccess = { snackbarMessage = "Report deleted" },
                                            onError = { err -> snackbarMessage = err }
                                        )
                                    },
                                    onAddNew = { showAddDialog = true }
                                )
                            }
                            1 -> AdminCommentsModerationTab(
                                comments = allComments,
                                onDeleteComment = { commentId ->
                                    viewModel.deleteComment(
                                        commentId,
                                        onSuccess = { snackbarMessage = "Comment removed" },
                                        onError = { snackbarMessage = it }
                                    )
                                }
                            )
                            else -> WatchTimeAnalyticsTab(
                                watchLogs = watchTimeLogs,
                                articles = articles,
                                comments = allComments,
                                isAdmin = false,
                                currentUserDisplayName = currentUserProfile?.displayName ?: currentUser?.displayName.orEmpty(),
                                onRefresh = { viewModel.refreshWatchTimeLogs() }
                            )
                        }
                    }
                }
            }
        }
    }
    }

    if (showInviteDialog) {
        InviteReporterDialog(
            existingReporters = reporters,
            onDismiss = { showInviteDialog = false },
            onInvite = { email, name, role, validityDays ->
                viewModel.inviteReporter(
                    email = email,
                    role = role,
                    displayName = name,
                    validityDays = validityDays,
                    onSuccess = { createdProfile ->
                        showInviteDialog = false
                        activeInviteProfile = createdProfile
                        snackbarMessage = "Invitation created with $validityDays days license!"
                    },
                    onError = { err -> snackbarMessage = err }
                )
            }
        )
    }

    activeInviteProfile?.let { profile ->
        val dynamicInviteLink = getDynamicInviteLink(profile)
        InviteSuccessDialog(
            profile = profile,
            appLink = dynamicInviteLink,
            onDismiss = { activeInviteProfile = null },
            onCopyLink = { link ->
                clipboardManager.setText(AnnotatedString(link))
                snackbarMessage = "Invitation link copied to clipboard!"
            },
            onShareLink = { shareLinkViaApps(profile) },
            onSendMail = { launchMailIntent(profile) }
        )
    }

    if (showAddDialog) {
        ArticleEditorDialog(
            article = null,
            viewModel = viewModel,
            onDismiss = { showAddDialog = false },
            onSave = { newArticle, onDone ->
                viewModel.addArticle(
                    newArticle,
                    onSuccess = {
                        onDone()
                        showAddDialog = false
                        publishedArticleTitle = newArticle.title
                        showPublishSuccessDialog = true
                        snackbarMessage = "✅ Successfully Done! Report published and live across all devices."
                        android.widget.Toast.makeText(context, "✅ Successfully Done! News published.", android.widget.Toast.LENGTH_SHORT).show()
                    },
                    onError = { err ->
                        onDone()
                        snackbarMessage = err
                        android.widget.Toast.makeText(context, err, android.widget.Toast.LENGTH_LONG).show()
                    }
                )
            }
        )
    }

    editingArticle?.let { article ->
        ArticleEditorDialog(
            article = article,
            viewModel = viewModel,
            onDismiss = { editingArticle = null },
            onSave = { updated, onDone ->
                viewModel.updateArticle(
                    updated,
                    onSuccess = {
                        onDone()
                        editingArticle = null
                        publishedArticleTitle = updated.title
                        showPublishSuccessDialog = true
                        snackbarMessage = "📝 Report Updated Successfully!"
                        try {
                            com.example.util.AppNotificationHelper.showNewsNotification(
                                context = context,
                                title = "News Updated",
                                message = "Your report '${updated.title}' has been updated.",
                                articleId = updated.id
                            )
                        } catch (_: Exception) {}
                    },
                    onError = { err ->
                        onDone()
                        snackbarMessage = err
                        android.widget.Toast.makeText(context, err, android.widget.Toast.LENGTH_LONG).show()
                    }
                )
            }
        )
    }

    // Success Published Popup
    if (showPublishSuccessDialog) {
        AlertDialog(
            onDismissRequest = { showPublishSuccessDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = SuccessGreen,
                    modifier = Modifier.size(52.dp)
                )
            },
            title = {
                Text(
                    text = "✅ Successfully Done! News Published",
                    fontWeight = FontWeight.ExtraBold,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Your news report has been successfully broadcasted and is now live across all mobile devices!",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    if (publishedArticleTitle.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = PrimaryIndigo.copy(alpha = 0.1f),
                            border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.3f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "📰 $publishedArticleTitle",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryIndigo,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { 
                        showPublishSuccessDialog = false
                        android.widget.Toast.makeText(context, "✅ Successfully Posted! Notification sent to all devices.", android.widget.Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SuccessGreen),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                ) {
                    Text("OK (Done)", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
        )
    }

    renewingReporter?.let { target ->
        var selectedMode by remember(target.id) { mutableStateOf("SET") } // "INCREASE", "DECREASE", "SET"
        var renewDays by remember(target.id) {
            mutableStateOf(if (target.daysRemaining > 0) target.daysRemaining.toString() else "30")
        }
        var isSavingLicense by remember(target.id) { mutableStateOf(false) }

        val currentRemaining = if (target.isLicenseExpired) 0 else target.daysRemaining
        val newDaysPreview = remember(renewDays, selectedMode, currentRemaining) {
            val d = renewDays.toIntOrNull() ?: 0
            when (selectedMode) {
                "INCREASE" -> currentRemaining + d
                "DECREASE" -> (currentRemaining - d).coerceAtLeast(0)
                else -> d.coerceAtLeast(0)
            }
        }

        AlertDialog(
            onDismissRequest = { if (!isSavingLicense) renewingReporter = null },
            icon = {
                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = null,
                    tint = PrimaryIndigo,
                    modifier = Modifier.size(36.dp)
                )
            },
            title = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Manage Reporter License",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = target.displayName.ifBlank { "Reporter" },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (target.email.isNotBlank()) {
                        Text(
                            text = target.email,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Current Status Pill
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (target.isLicenseExpired) Color.Red.copy(alpha = 0.1f) else SuccessGreen.copy(alpha = 0.1f),
                        border = BorderStroke(1.dp, if (target.isLicenseExpired) Color.Red.copy(alpha = 0.3f) else SuccessGreen.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Current Balance:", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                            Text(
                                text = if (target.isLicenseExpired) "EXPIRED (0 DAYS)" else "$currentRemaining DAYS",
                                color = if (target.isLicenseExpired) Color.Red else SuccessGreen,
                                fontWeight = FontWeight.ExtraBold,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }

                    // Mode Selection Tabs (Set / Add / Reduce)
                    Text("Action Mode", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            Triple("SET", "Set Exact", currentRemaining.coerceAtLeast(1).toString()),
                            Triple("INCREASE", "Add (+)", "15"),
                            Triple("DECREASE", "Reduce (-)", "7")
                        ).forEach { (mode, label, defaultVal) ->
                            val isSelected = selectedMode == mode
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    selectedMode = mode
                                    renewDays = defaultVal
                                },
                                label = {
                                    Text(
                                        text = label,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = PrimaryIndigo,
                                    selectedLabelColor = Color.White
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // Scrollable Quick Preset Chips based on mode
                    val presets = when (selectedMode) {
                        "INCREASE" -> listOf("7", "15", "30", "60", "90")
                        "DECREASE" -> listOf("3", "7", "15", "30")
                        else -> listOf("7", "15", "30", "60", "90", "365")
                    }
                    Text("Quick Presets", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        presets.forEach { preset ->
                            val isChosen = renewDays == preset
                            SuggestionChip(
                                onClick = { renewDays = preset },
                                label = {
                                    Text(
                                        when (selectedMode) {
                                            "INCREASE" -> "+$preset d"
                                            "DECREASE" -> "-$preset d"
                                            else -> "$preset d"
                                        },
                                        fontSize = 11.sp,
                                        fontWeight = if (isChosen) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = if (isChosen) PrimaryIndigo.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant
                                ),
                                shape = RoundedCornerShape(8.dp)
                            )
                        }
                    }

                    // Numeric Input Field with -1 / +1 Day Steppers
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalIconButton(
                            onClick = {
                                val curr = renewDays.toIntOrNull() ?: 0
                                renewDays = (curr - 1).coerceAtLeast(0).toString()
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Default.Remove, contentDescription = "Decrease by 1 day")
                        }

                        OutlinedTextField(
                            value = renewDays,
                            onValueChange = { if (it.all { c -> c.isDigit() } && it.length <= 4) renewDays = it },
                            label = {
                                Text(
                                    when (selectedMode) {
                                        "INCREASE" -> "Days to Add"
                                        "DECREASE" -> "Days to Reduce"
                                        else -> "Exact Days"
                                    },
                                    maxLines = 1
                                )
                            },
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                            ),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        )

                        FilledTonalIconButton(
                            onClick = {
                                val curr = renewDays.toIntOrNull() ?: 0
                                renewDays = (curr + 1).coerceAtMost(9999).toString()
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Increase by 1 day")
                        }
                    }

                    Text(
                        text = when (selectedMode) {
                            "INCREASE" -> "Adds these days onto current balance ($currentRemaining days)."
                            "DECREASE" -> "Subtracts these days from current balance ($currentRemaining days)."
                            else -> "Sets exact license validity starting today (0 days = expired)."
                        },
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // Live Result Preview
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = (if (newDaysPreview <= 0) Color.Red else PrimaryIndigo).copy(alpha = 0.1f),
                        border = BorderStroke(1.5.dp, (if (newDaysPreview <= 0) Color.Red else PrimaryIndigo).copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("New Validity:", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = if (newDaysPreview <= 0) "EXPIRED (0 Days)" else "$newDaysPreview Days",
                                fontWeight = FontWeight.Black,
                                fontSize = 16.sp,
                                color = if (newDaysPreview <= 0) Color.Red else PrimaryIndigo
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isSavingLicense,
                    onClick = {
                        isSavingLicense = true
                        val finalDays = newDaysPreview
                        viewModel.renewReporterLicense(
                            userId = target.id,
                            days = finalDays,
                            reporterEmail = target.email,
                            onSuccess = {
                                isSavingLicense = false
                                renewingReporter = null
                                val msg = "✅ License updated: $finalDays days validity for ${target.displayName.ifBlank { "Reporter" }}"
                                snackbarMessage = msg
                                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
                            },
                            onError = {
                                isSavingLicense = false
                                snackbarMessage = it
                                android.widget.Toast.makeText(context, "Error updating license: $it", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.testTag("license_apply_button")
                ) {
                    if (isSavingLicense) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(if (isSavingLicense) "Saving..." else "Apply & Save", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isSavingLicense,
                    onClick = { renewingReporter = null }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
fun InviteReporterDialog(
    existingReporters: List<UserProfile>,
    onDismiss: () -> Unit,
    onInvite: (email: String, name: String, role: String, validityDays: Int) -> Unit
) {
    var email by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var validityDaysText by remember { mutableStateOf("30") }
    var emailError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(PrimaryIndigo.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PersonAdd,
                        contentDescription = null,
                        tint = PrimaryIndigo,
                        modifier = Modifier.size(28.dp)
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Invite News Reporter",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "Enter Google/Gmail account to grant newsroom access upon sign-in.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = email,
                    onValueChange = {
                        email = it
                        emailError = null
                    },
                    label = { Text("Gmail / Google Email Address") },
                    placeholder = { Text("reporter@gmail.com") },
                    leadingIcon = { Icon(Icons.Default.Email, contentDescription = null, tint = PrimaryIndigo) },
                    isError = emailError != null,
                    supportingText = emailError?.let { { Text(it, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold) } },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                )

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Reporter Display Name") },
                    placeholder = { Text("Rahul Sharma") },
                    leadingIcon = { Icon(Icons.Default.Person, contentDescription = null, tint = PrimaryIndigo) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                )

                // License validity selector
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("License Validity Period", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = PrimaryIndigo)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val presets = listOf("7" to "7 Days", "30" to "30 Days", "90" to "90 Days", "365" to "1 Year")
                        presets.forEach { (days, label) ->
                            FilterChip(
                                selected = validityDaysText == days,
                                onClick = { validityDaysText = days },
                                label = { Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    OutlinedTextField(
                        value = validityDaysText,
                        onValueChange = { if (it.all { char -> char.isDigit() }) validityDaysText = it },
                        label = { Text("Custom Validity (Days)") },
                        leadingIcon = { Icon(Icons.Default.DateRange, contentDescription = null, tint = SecondaryTeal) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    )
                }

                // Role Permissions Info (Strict SuperAdmin isolation: invites grant Editorial Reporter access)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Role & Permissions", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = PrimaryIndigo)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = SecondaryTeal.copy(alpha = 0.14f),
                        border = BorderStroke(1.5.dp, SecondaryTeal),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Verified, contentDescription = null, tint = SecondaryTeal, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text("Official News Reporter", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                Text(
                                    "Can publish, edit, and moderate stories during active license. Brand Kit & system settings remain Administrator-only.",
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    lineHeight = 14.sp
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanEmail = email.trim().lowercase().take(150)
                    val daysInt = (validityDaysText.toIntOrNull() ?: 30).coerceIn(1, 36500)
                    if (cleanEmail.isBlank() || !cleanEmail.contains("@")) {
                        emailError = "Please enter a valid Gmail address"
                    } else if (existingReporters.any { it.email.trim().equals(cleanEmail, ignoreCase = true) }) {
                        emailError = "This reporter is already invited or registered."
                    } else {
                        onInvite(cleanEmail, name.trim().ifBlank { "News Reporter" }.take(100), UserRole.REPORTER.name, daysInt)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.height(44.dp)
            ) {
                Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Invite & Share Link", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(44.dp)) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun InviteSuccessDialog(
    profile: UserProfile,
    appLink: String,
    onDismiss: () -> Unit,
    onCopyLink: (String) -> Unit,
    onShareLink: () -> Unit,
    onSendMail: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = SuccessGreen)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Invitation Ready", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = PrimaryIndigo.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(profile.displayName, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyLarge)
                        Text(profile.email, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(modifier = Modifier.height(4.dp))
                        Badge(containerColor = AccentAmber.copy(alpha = 0.2f)) {
                            Text("ROLE: ${profile.role}", color = AccentAmber, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(4.dp))
                        }
                    }
                }

                Text("Direct App Invitation Link:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = appLink,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        IconButton(onClick = { onCopyLink(appLink) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy Link", tint = PrimaryIndigo, modifier = Modifier.size(16.dp))
                        }
                    }
                }

                Text(
                    text = "If email app did not open automatically, copy the invitation link above or share via WhatsApp / SMS below.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onCopyLink(appLink) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Copy Link", fontSize = 11.sp)
                    }

                    Button(
                        onClick = onShareLink,
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Share Link", fontSize = 11.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSendMail,
                colors = ButtonDefaults.buttonColors(containerColor = SecondaryTeal),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Default.Email, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Open Email App")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
fun AdminCommentsModerationTab(
    comments: List<ArticleComment>,
    onDeleteComment: (String) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }

    val filteredComments = comments.filter { comment ->
        searchQuery.isBlank() ||
                comment.commentText.contains(searchQuery, ignoreCase = true) ||
                comment.articleTitle.contains(searchQuery, ignoreCase = true) ||
                comment.userName.contains(searchQuery, ignoreCase = true) ||
                comment.userEmail.contains(searchQuery, ignoreCase = true)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Text(
            text = "💬 Community Comments & Feedback Moderation",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Monitor and moderate public comments posted across all news articles",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(12.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Filter comments by user, text, or story title...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = PrimaryIndigo) },
            trailingIcon = if (searchQuery.isNotEmpty()) {
                { IconButton(onClick = { searchQuery = "" }) { Icon(Icons.Default.Close, contentDescription = "Clear") } }
            } else null,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp)
        )

        Spacer(modifier = Modifier.height(14.dp))

        if (filteredComments.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (searchQuery.isBlank()) "No community comments posted yet." else "No comments match your search.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 80.dp)
            ) {
                items(filteredComments.distinctBy { it.id }, key = { it.id }) { comment ->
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
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = PrimaryIndigo.copy(alpha = 0.12f)
                                ) {
                                    Text(
                                        text = comment.articleTitle.ifBlank { "News Story" },
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = PrimaryIndigo,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }

                                TextButton(
                                    onClick = { onDeleteComment(comment.id) },
                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                ) {
                                    Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Delete", fontSize = 12.sp)
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            Text(
                                text = comment.commentText,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "👤 ${comment.userName} (${comment.userEmail.ifBlank { "Anonymous" }})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Text(
                                    text = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(comment.createdAtMillis)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AdminReportsListTab(
    articles: List<NewsArticle>,
    comments: List<ArticleComment> = emptyList(),
    onRefresh: () -> Unit = {},
    onEdit: (NewsArticle) -> Unit,
    onDelete: (NewsArticle) -> Unit,
    onAddNew: () -> Unit
) {
    LaunchedEffect(Unit) {
        onRefresh()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Published News Stories",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Manage breaking news, marquee tickers, and feed stories",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh news", tint = PrimaryIndigo)
                }
                FilledTonalButton(
                    onClick = onAddNew,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.testTag("add_report_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New")
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        var articlePendingDelete by remember { mutableStateOf<NewsArticle?>(null) }

        if (articles.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text("No news reports found. Tap '+ New' to publish.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 90.dp)
            ) {
                items(articles.distinctBy { it.id }, key = { it.id }) { article ->
                    val realCommentCount = comments.count { it.articleId == article.id }
                    AdminReportItemCard(
                        article = article,
                        commentsCount = realCommentCount,
                        onEdit = { onEdit(article) },
                        onDelete = { articlePendingDelete = article }
                    )
                }
            }
        }

        articlePendingDelete?.let { target ->
            AlertDialog(
                onDismissRequest = { articlePendingDelete = null },
                icon = {
                    Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                },
                title = { Text("Delete News Report?", fontWeight = FontWeight.Bold) },
                text = {
                    Text("Permanently remove \"${target.title}\" from all feeds and clear its notifications across devices?")
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val toDelete = target
                            articlePendingDelete = null
                            onDelete(toDelete)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) {
                        Text("Delete Report", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { articlePendingDelete = null }) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

@Composable
fun AdminReportItemCard(
    article: NewsArticle,
    commentsCount: Int = 0,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Language Badge
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = PrimaryIndigo.copy(alpha = 0.12f)
                    ) {
                        Text(
                            text = "${article.language} • ${article.category}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = PrimaryIndigo,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }

                    if (article.isVideoArticle) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = BreakingRed.copy(alpha = 0.12f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = BreakingRed, modifier = Modifier.size(12.dp))
                                Spacer(modifier = Modifier.width(2.dp))
                                Text("YouTube", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = BreakingRed)
                            }
                        }
                    }
                }

                if (article.isBreaking || article.newsType == "BREAKING") {
                    Badge(containerColor = BreakingRed) {
                        Text("BREAKING", fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp))
                    }
                } else if (article.newsType == "SCROLLING_TICKER") {
                    Badge(containerColor = SecondaryTeal) {
                        Text("TICKER", fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp))
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        text = article.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = "📍 ${article.location} • By ${article.authorName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = "👁️ ${article.viewsCount}  •  ❤️ ${article.likesCount}  •  💬 $commentsCount  •  ⏱️ ${formatWatchDuration(article.totalWatchTimeSeconds)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = PrimaryIndigo
                    )
                }

                val thumb = article.effectiveThumbnail
                if (thumb.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(RoundedCornerShape(12.dp))
                    ) {
                        CityVoiceImage(
                            source = thumb,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onEdit, modifier = Modifier.testTag("edit_article_${article.id}")) {
                    Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Edit")
                }
                Spacer(modifier = Modifier.width(8.dp))
                TextButton(
                    onClick = onDelete,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("delete_article_${article.id}")
                ) {
                    Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Delete")
                }
            }
        }
    }
}

@Composable
fun AdminReportersManagementTab(
    reporters: List<UserProfile>,
    onRefresh: () -> Unit = {},
    onInviteClick: () -> Unit,
    onShareInvite: (UserProfile) -> Unit,
    onToggleStatus: (UserProfile, Boolean) -> Unit,
    onPromoteAdmin: (UserProfile) -> Unit,
    onRenewLicense: (UserProfile) -> Unit,
    onDeleteReporter: (UserProfile) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf("ALL") }
    var reporterPendingDelete by remember { mutableStateOf<UserProfile?>(null) }

    LaunchedEffect(Unit) {
        onRefresh()
    }

    val uniqueReporters = remember(reporters) {
        reporters.distinctBy { it.email.trim().lowercase().ifBlank { it.id } }
    }

    val totalCount = uniqueReporters.size
    val activeCount = uniqueReporters.count { it.isActive && !it.isLicenseExpired && !it.isInvited }
    val invitedCount = uniqueReporters.count { it.isInvited && it.isActive && !it.isLicenseExpired }
    val expiredCount = uniqueReporters.count { it.isLicenseExpired }
    val blockedCount = uniqueReporters.count { !it.isActive && !it.isLicenseExpired }

    val filteredReporters = remember(uniqueReporters, searchQuery, selectedFilter) {
        uniqueReporters.filter { reporter ->
            val matchesSearch = searchQuery.isBlank() ||
                    reporter.displayName.contains(searchQuery, ignoreCase = true) ||
                    reporter.email.contains(searchQuery, ignoreCase = true) ||
                    reporter.role.contains(searchQuery, ignoreCase = true)

            val matchesFilter = when (selectedFilter) {
                "ACTIVE" -> reporter.isActive && !reporter.isLicenseExpired && !reporter.isInvited
                "INVITED" -> reporter.isInvited && reporter.isActive && !reporter.isLicenseExpired
                "EXPIRED" -> reporter.isLicenseExpired
                "BLOCKED" -> !reporter.isActive && !reporter.isLicenseExpired
                else -> true
            }

            matchesSearch && matchesFilter
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("reporters_management_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header bar with refresh & invite action
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Reporter & License Manager",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Manage journalist access, license validity & admin permissions",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Refresh Reporters",
                            tint = PrimaryIndigo,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    Button(
                        onClick = onInviteClick,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier.height(48.dp)
                    ) {
                        Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Invite", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }

        // Hero Stats Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = PrimaryIndigo.copy(alpha = 0.08f)),
                border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.2f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceAround
                ) {
                    StatColumn(label = "Total", count = totalCount.toString(), color = MaterialTheme.colorScheme.onSurface)
                    StatColumn(label = "Active", count = activeCount.toString(), color = SuccessGreen)
                    StatColumn(label = "Invited", count = invitedCount.toString(), color = AccentAmber)
                    StatColumn(label = "Expired", count = expiredCount.toString(), color = Color.Red)
                    StatColumn(label = "Blocked", count = blockedCount.toString(), color = MaterialTheme.colorScheme.error)
                }
            }
        }

        // Search bar & Filter Chips
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search by name, email, or role...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = PrimaryIndigo) },
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        {
                            IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    } else null,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    singleLine = true
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val filterOptions = listOf(
                        "ALL" to "All ($totalCount)",
                        "ACTIVE" to "Active ($activeCount)",
                        "INVITED" to "Invited ($invitedCount)",
                        "EXPIRED" to "Expired ($expiredCount)",
                        "BLOCKED" to "Blocked ($blockedCount)"
                    )
                    filterOptions.forEach { (filterKey, filterLabel) ->
                        val isSelected = selectedFilter == filterKey
                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedFilter = filterKey },
                            label = {
                                Text(
                                    filterLabel,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = PrimaryIndigo,
                                selectedLabelColor = Color.White
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.height(36.dp)
                        )
                    }
                }
            }
        }

        if (filteredReporters.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            Icons.Default.PeopleOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = if (searchQuery.isBlank()) "No reporters match this filter." else "No reporters found matching '$searchQuery'",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        } else {
            items(filteredReporters, key = { it.id }) { reporter ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Box(
                                    modifier = Modifier
                                        .size(46.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (reporter.isAdmin) PrimaryIndigo.copy(alpha = 0.2f)
                                            else if (reporter.isInvited) AccentAmber.copy(alpha = 0.2f)
                                            else if (reporter.isLicenseExpired) Color.Red.copy(alpha = 0.2f)
                                            else if (reporter.isActive) SuccessGreen.copy(alpha = 0.2f)
                                            else Color.Red.copy(alpha = 0.2f)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (reporter.isAdmin) Icons.Default.Shield
                                            else if (reporter.isInvited) Icons.Default.MailOutline
                                            else if (reporter.isLicenseExpired) Icons.Default.HourglassDisabled
                                            else Icons.Default.Person,
                                        contentDescription = null,
                                        tint = if (reporter.isAdmin) PrimaryIndigo
                                            else if (reporter.isInvited) AccentAmber
                                            else if (reporter.isLicenseExpired) Color.Red
                                            else if (reporter.isActive) SuccessGreen
                                            else Color.Red,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Column {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = reporter.displayName.ifBlank { "Journalist" },
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Badge(
                                            containerColor = if (reporter.isAdmin) PrimaryIndigo.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant
                                        ) {
                                            Text(
                                                text = if (reporter.isAdmin) "ADMIN" else "REPORTER",
                                                color = if (reporter.isAdmin) PrimaryIndigo else MaterialTheme.colorScheme.onSurfaceVariant,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    if (reporter.email.isNotBlank()) {
                                        Text(
                                            text = reporter.email,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            StatusChip(reporter = reporter)
                        }

                        // Prominent License Validity Box (for all non-SuperAdmin staff)
                        if (!reporter.isSuperAdmin) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (reporter.isLicenseExpired) Color.Red.copy(alpha = 0.08f)
                                        else if (reporter.daysRemaining <= 7) AccentAmber.copy(alpha = 0.1f)
                                        else PrimaryIndigo.copy(alpha = 0.08f),
                                border = BorderStroke(
                                    1.dp,
                                    if (reporter.isLicenseExpired) Color.Red.copy(alpha = 0.35f)
                                    else if (reporter.daysRemaining <= 7) AccentAmber.copy(alpha = 0.45f)
                                    else PrimaryIndigo.copy(alpha = 0.25f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = if (reporter.isLicenseExpired) Icons.Default.HourglassDisabled
                                                              else if (reporter.daysRemaining <= 7) Icons.Default.Warning
                                                              else Icons.Default.HourglassTop,
                                                contentDescription = null,
                                                tint = if (reporter.isLicenseExpired) Color.Red
                                                       else if (reporter.daysRemaining <= 7) AccentAmber
                                                       else SuccessGreen,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "REPORTER LICENSE VALIDITY",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }

                                        Surface(
                                            shape = RoundedCornerShape(20.dp),
                                            color = if (reporter.isLicenseExpired) Color.Red
                                                    else if (reporter.daysRemaining <= 7) AccentAmber
                                                    else SuccessGreen
                                        ) {
                                            Text(
                                                text = if (reporter.isLicenseExpired) "EXPIRED (0 DAYS)"
                                                       else "${reporter.daysRemaining} DAYS REMAINING",
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 11.sp,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(10.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = if (reporter.isLicenseExpired) "0 Days" else "${reporter.daysRemaining} Days",
                                                fontSize = 24.sp,
                                                fontWeight = FontWeight.Black,
                                                color = if (reporter.isLicenseExpired) Color.Red
                                                        else if (reporter.daysRemaining <= 7) AccentAmber
                                                        else PrimaryIndigo
                                            )
                                            Text(
                                                text = when {
                                                    reporter.isLicenseExpired -> "License expired • Publishing blocked"
                                                    reporter.isInvited -> "Pending first sign-in • ${reporter.daysRemaining}d ready"
                                                    reporter.daysRemaining <= 7 -> "Renewal needed within 7 days"
                                                    else -> "Active editorial validity balance"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (reporter.isLicenseExpired) Color.Red else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(8.dp))

                                        // Primary Manage License Button
                                        Button(
                                            onClick = { onRenewLicense(reporter) },
                                            shape = RoundedCornerShape(12.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                            modifier = Modifier
                                                .height(48.dp)
                                                .testTag("license_manage_button_${reporter.id}")
                                        ) {
                                            Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text("Manage Days", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    val progress = (reporter.daysRemaining.toFloat() / 365f).coerceIn(0f, 1f)
                                    LinearProgressIndicator(
                                        progress = { if (reporter.isLicenseExpired) 0f else progress },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(6.dp)
                                            .clip(RoundedCornerShape(3.dp)),
                                        color = if (reporter.isLicenseExpired) Color.Red else if (reporter.daysRemaining <= 7) AccentAmber else SuccessGreen,
                                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                                    )
                                }
                            }
                        } else {
                            Spacer(modifier = Modifier.height(8.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = PrimaryIndigo.copy(alpha = 0.08f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.Verified, contentDescription = null, tint = PrimaryIndigo, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "SuperAdmin • Perpetual & Unlimited Editorial Access",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = PrimaryIndigo
                                    )
                                }
                            }
                        }

                        if (!reporter.isSuperAdmin) {
                            Spacer(modifier = Modifier.height(12.dp))

                            // Clean Actions Bar (No duplicate Renew button)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (reporter.isInvited) {
                                    OutlinedButton(
                                        onClick = { onShareInvite(reporter) },
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                        modifier = Modifier.height(48.dp)
                                    ) {
                                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(17.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Share Link", fontSize = 13.sp)
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                }

                                if (reporter.isActive) {
                                    OutlinedButton(
                                        onClick = { onToggleStatus(reporter, false) },
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.Red),
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                        modifier = Modifier.height(48.dp)
                                    ) {
                                        Text("Block", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                    }
                                } else {
                                    Button(
                                        onClick = { onToggleStatus(reporter, true) },
                                        colors = ButtonDefaults.buttonColors(containerColor = SuccessGreen),
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                        modifier = Modifier.height(48.dp)
                                    ) {
                                        Text("Activate", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                    }
                                }

                                Spacer(modifier = Modifier.width(8.dp))
                                IconButton(
                                    onClick = { reporterPendingDelete = reporter },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Delete Reporter",
                                        tint = Color.Red,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    reporterPendingDelete?.let { pendingUser ->
        AlertDialog(
            onDismissRequest = { reporterPendingDelete = null },
            icon = {
                Icon(
                    imageVector = Icons.Default.DeleteForever,
                    contentDescription = null,
                    tint = Color.Red,
                    modifier = Modifier.size(36.dp)
                )
            },
            title = {
                Text(
                    text = "Remove Reporter Access?",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Are you sure you want to delete ${pendingUser.displayName.ifBlank { pendingUser.email.ifBlank { "this reporter" } }}? Their editorial license and portal access will be revoked immediately.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        reporterPendingDelete = null
                        onDeleteReporter(pendingUser)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Red),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Delete", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { reporterPendingDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun StatColumn(label: String, count: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = count, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = color)
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun StatusChip(reporter: UserProfile) {
    val (statusText, chipColor, textColor) = when {
        reporter.isInvited -> Triple("INVITED", AccentAmber.copy(alpha = 0.2f), AccentAmber)
        reporter.isLicenseExpired -> Triple("EXPIRED", Color.Red.copy(alpha = 0.2f), Color.Red)
        reporter.isActive -> Triple("ACTIVE", SuccessGreen.copy(alpha = 0.2f), SuccessGreen)
        else -> Triple("BLOCKED", Color.Red.copy(alpha = 0.2f), Color.Red)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = chipColor
    ) {
        Text(
            text = statusText,
            color = textColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun AdminAppConfigTab(
    appConfig: AppConfig,
    customFonts: List<com.example.model.CustomFontItem> = emptyList(),
    onUploadImage: ((Uri, (String) -> Unit, (String) -> Unit) -> Unit)? = null,
    onUploadCustomFont: ((Uri, String, (com.example.model.CustomFontItem) -> Unit, (String) -> Unit) -> Unit)? = null,
    onDeleteCustomFont: ((com.example.model.CustomFontItem, () -> Unit, (String) -> Unit) -> Unit)? = null,
    onSaveConfig: (AppConfig) -> Unit
) {
    val localContext = androidx.compose.ui.platform.LocalContext.current
    var appName by remember(appConfig.appName) { mutableStateOf(appConfig.appName) }
    var tagline by remember(appConfig.tagline) { mutableStateOf(appConfig.tagline) }
    var aboutText by remember(appConfig.aboutText) { mutableStateOf(appConfig.aboutText) }
    var helpEmail by remember(appConfig.helpContactEmail) { mutableStateOf(appConfig.helpContactEmail) }
    var helpPhone by remember(appConfig.helpContactPhone) { mutableStateOf(appConfig.helpContactPhone) }
    var helplineAddress by remember(appConfig.helplineAddress) { mutableStateOf(appConfig.helplineAddress) }
    var secretPin by remember(appConfig.secretPin) { mutableStateOf(appConfig.secretPin) }
    var appVersion by remember(appConfig.appVersion) { mutableStateOf(appConfig.appVersion) }
    var customLogoUrl by remember(appConfig.customLogoUrl) { mutableStateOf(appConfig.customLogoUrl) }
    var defaultFontFamily by remember(appConfig.defaultFontFamily) { mutableStateOf(appConfig.defaultFontFamily) }
    var scrollingMarqueeText by remember(appConfig.scrollingMarqueeText) { mutableStateOf(appConfig.scrollingMarqueeText) }
    var latestVersion by remember(appConfig.latestVersion) { mutableStateOf(appConfig.latestVersion) }
    var updateTitle by remember(appConfig.updateTitle) { mutableStateOf(appConfig.updateTitle) }
    var updateNotes by remember(appConfig.updateNotes) { mutableStateOf(appConfig.updateNotes) }
    var updateApkUrl by remember(appConfig.updateApkUrl) { mutableStateOf(appConfig.updateApkUrl) }
    var isUpdateForce by remember(appConfig.isUpdateForce) { mutableStateOf(appConfig.isUpdateForce) }
    var updateBroadcastActive by remember(appConfig.updateBroadcastActive) { mutableStateOf(appConfig.updateBroadcastActive) }
    var isAppSuspended by remember(appConfig.isAppSuspended) { mutableStateOf(appConfig.isAppSuspended) }
    var suspensionMessage by remember(appConfig.suspensionMessage) { mutableStateOf(appConfig.suspensionMessage) }
    var termsAndConditionsNote by remember(appConfig.termsAndConditionsNote) { mutableStateOf(appConfig.termsAndConditionsNote) }

    var isUploadingLogo by remember { mutableStateOf(false) }
    var customFontNameDraft by remember { mutableStateOf("") }
    var isUploadingFont by remember { mutableStateOf(false) }
    var fontUploadError by remember { mutableStateOf<String?>(null) }
    var pendingDeleteFont by remember { mutableStateOf<com.example.model.CustomFontItem?>(null) }

    val logoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null && onUploadImage != null) {
            isUploadingLogo = true
            onUploadImage(
                uri,
                { uploadedUrl ->
                    customLogoUrl = uploadedUrl
                    isUploadingLogo = false
                },
                { err ->
                    isUploadingLogo = false
                    android.widget.Toast.makeText(
                        localContext,
                        err.ifBlank { "Failed to upload logo image." },
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            )
        }
    }

    val fontPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null && onUploadCustomFont != null) {
            fontUploadError = null
            isUploadingFont = true
            onUploadCustomFont(
                uri,
                customFontNameDraft.trim(),
                { saved ->
                    isUploadingFont = false
                    customFontNameDraft = ""
                    fontUploadError = null
                    android.widget.Toast.makeText(
                        localContext,
                        "Uploaded '${saved.name}'. Tap 'Use Global' to apply app-wide!",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                },
                { err ->
                    isUploadingFont = false
                    fontUploadError = err.ifBlank { "Failed to upload custom font file." }
                }
            )
        }
    }

    LaunchedEffect(appConfig) {
        appName = appConfig.appName
        tagline = appConfig.tagline
        aboutText = appConfig.aboutText
        helpEmail = appConfig.helpContactEmail
        helpPhone = appConfig.helpContactPhone
        helplineAddress = appConfig.helplineAddress
        secretPin = appConfig.secretPin
        appVersion = appConfig.appVersion
        customLogoUrl = appConfig.customLogoUrl
        defaultFontFamily = appConfig.defaultFontFamily
        scrollingMarqueeText = appConfig.scrollingMarqueeText
        latestVersion = appConfig.latestVersion
        updateTitle = appConfig.updateTitle
        updateNotes = appConfig.updateNotes
        updateApkUrl = appConfig.updateApkUrl
        isUpdateForce = appConfig.isUpdateForce
        updateBroadcastActive = appConfig.updateBroadcastActive
        isAppSuspended = appConfig.isAppSuspended
        suspensionMessage = appConfig.suspensionMessage
        termsAndConditionsNote = appConfig.termsAndConditionsNote
    }

    val builtInFontsList = listOf("Default", "Kannada", "Anek Kannada", "Noto Serif Kannada", "Hubballi", "Baloo", "Poppins", "Playfair", "Roboto Mono", "Serif", "Monospace", "Cursive")
    val customFontNames = customFonts.map { it.name }.filter { name ->
        builtInFontsList.none { it.equals(name, ignoreCase = true) }
    }
    val fontsList = customFontNames + builtInFontsList

    fun buildUpdatedConfig(
        overrideSuspended: Boolean = isAppSuspended,
        overrideForce: Boolean = isUpdateForce,
        overrideBroadcast: Boolean = updateBroadcastActive,
        overrideApkUrl: String = updateApkUrl,
        overrideDefaultFont: String = defaultFontFamily
    ): AppConfig {
        return appConfig.copy(
            appName = appName,
            tagline = tagline,
            aboutText = aboutText,
            helpContactEmail = helpEmail,
            helpContactPhone = helpPhone,
            helplineAddress = helplineAddress,
            secretPin = secretPin,
            appVersion = appVersion,
            customLogoUrl = customLogoUrl,
            defaultFontFamily = overrideDefaultFont,
            scrollingMarqueeText = scrollingMarqueeText,
            latestVersion = latestVersion,
            updateTitle = updateTitle,
            updateNotes = updateNotes,
            updateApkUrl = overrideApkUrl,
            isUpdateForce = overrideForce,
            updateBroadcastActive = overrideBroadcast,
            isAppSuspended = overrideSuspended,
            suspensionMessage = suspensionMessage,
            termsAndConditionsNote = termsAndConditionsNote.ifBlank { AppConfig.DEFAULT_TERMS_AND_CONDITIONS }
        )
    }

    fun triggerSave() {
        onSaveConfig(buildUpdatedConfig())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header & Sticky Save Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "🎨 Brand Kit & Configuration",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Upload local app logo, set app name, typography, ticker text & maintenance settings",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Button(
                onClick = { triggerSave() },
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.height(44.dp)
            ) {
                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Save", fontWeight = FontWeight.Bold)
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        OutlinedTextField(
            value = appName,
            onValueChange = { appName = it },
            label = { Text("App Name (Branding)") },
            placeholder = { Text("Enter app title e.g. CityVoice") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            singleLine = true
        )

        // Local Logo Upload & Preview Card
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("App Header & Gateway Logo Icon", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        modifier = Modifier.size(60.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = PrimaryIndigo,
                        shadowElevation = 3.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (customLogoUrl.isNotBlank()) {
                                CityVoiceImage(
                                    source = customLogoUrl,
                                    contentDescription = "Logo Preview",
                                    contentScale = ContentScale.Crop,
                                    showBrandedFallbackOnError = false,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(Icons.Default.Campaign, contentDescription = null, tint = Color.White, modifier = Modifier.size(30.dp))
                            }
                        }
                    }

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            onClick = {
                                logoPickerLauncher.launch(
                                    androidx.activity.result.PickVisualMediaRequest(
                                        ActivityResultContracts.PickVisualMedia.ImageOnly
                                    )
                                )
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                            enabled = !isUploadingLogo,
                            modifier = Modifier.fillMaxWidth().height(42.dp)
                        ) {
                            if (isUploadingLogo) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Uploading Logo...", fontSize = 12.sp)
                            } else {
                                Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Choose & Upload Local Logo", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }

                        if (customLogoUrl.isNotBlank()) {
                            OutlinedButton(
                                onClick = { customLogoUrl = "" },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth().height(36.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(14.dp), tint = Color.Red)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Reset to Default Icon", fontSize = 11.sp, color = Color.Red)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Or Select Preset:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        val presets = listOf(
                            "News Hub" to "https://images.unsplash.com/photo-1585829365295-ab7cd400c167?w=120&auto=format&fit=crop&q=80",
                            "Metro Press" to "https://images.unsplash.com/photo-1504711434969-e33886168f5c?w=120&auto=format&fit=crop&q=80",
                            "Golden Mic" to "https://images.unsplash.com/photo-1590602847861-f357a9332bbc?w=120&auto=format&fit=crop&q=80"
                        )
                        presets.forEach { (name, url) ->
                            FilterChip(
                                selected = customLogoUrl == url,
                                onClick = { customLogoUrl = url },
                                label = { Text(name, fontSize = 11.sp) }
                            )
                        }
                    }
                }
            }
        }

        // Custom Brand Fonts Upload & Management Card (.ttf / .otf)
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
            border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.25f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.FontDownload,
                            contentDescription = null,
                            tint = PrimaryIndigo,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Custom Brand Fonts (.ttf / .otf)",
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Badge(containerColor = PrimaryIndigo.copy(alpha = 0.14f)) {
                        Text(
                            text = "${customFonts.size} Uploaded",
                            color = PrimaryIndigo,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                Text(
                    text = "Upload TrueType (.ttf) or OpenType (.otf) font files from your device. Uploaded fonts sync across all readers & can be applied app-wide or per report.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = customFontNameDraft,
                    onValueChange = { customFontNameDraft = it.take(60) },
                    label = { Text("Font Display Name (Optional)") },
                    placeholder = { Text("Auto-named from file if blank, e.g. Royal Headline") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_font_name_input")
                )

                Button(
                    onClick = {
                        fontUploadError = null
                        fontPickerLauncher.launch(arrayOf("*/*"))
                    },
                    enabled = !isUploadingFont && onUploadCustomFont != null,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("upload_custom_font_button")
                ) {
                    if (isUploadingFont) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Validating & Syncing Font...", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    } else {
                        Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Upload Custom Font (.ttf / .otf)", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }

                if (!fontUploadError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = fontUploadError.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                if (customFonts.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                    customFonts.forEach { font ->
                        val isActiveGlobal = defaultFontFamily.equals(font.name, ignoreCase = true)
                        val fontPreviewFamily = com.example.util.CustomFontManager.resolveFontFamily(
                            font.name,
                            fallbackGlobalFont = "Default"
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isActiveGlobal) PrimaryIndigo.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                width = if (isActiveGlobal) 1.5.dp else 1.dp,
                                color = if (isActiveGlobal) PrimaryIndigo else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = font.name,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = SecondaryTeal.copy(alpha = 0.15f)
                                            ) {
                                                Text(
                                                    text = "${font.format.uppercase()} • ${font.fileSizeLabel}",
                                                    color = SecondaryTeal,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = font.fileName,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    IconButton(
                                        onClick = { pendingDeleteFont = font },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("custom_font_delete_${font.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.DeleteOutline,
                                            contentDescription = "Delete ${font.name}",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "Breaking News • The quick brown fox 123 • ಕನ್ನಡ",
                                        fontFamily = fontPreviewFamily,
                                        fontSize = 14.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    if (isActiveGlobal) {
                                        OutlinedButton(
                                            onClick = {
                                                defaultFontFamily = "Default"
                                                onSaveConfig(buildUpdatedConfig(overrideDefaultFont = "Default"))
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("custom_font_use_${font.id}")
                                        ) {
                                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = SecondaryTeal, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Active App-Wide (Tap to Reset)", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    } else {
                                        Button(
                                            onClick = {
                                                defaultFontFamily = font.name
                                                onSaveConfig(buildUpdatedConfig(overrideDefaultFont = font.name))
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = SecondaryTeal),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("custom_font_use_${font.id}")
                                        ) {
                                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Use App-Wide", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Text("Default Global Typography Font", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            fontsList.forEach { font ->
                val isSelected = defaultFontFamily.equals(font, ignoreCase = true)
                val isUploadedCustom = customFontNames.any { it.equals(font, ignoreCase = true) }
                val resolvedFamily = if (font.equals("Default", ignoreCase = true)) {
                    FontFamily.Default
                } else {
                    com.example.util.CustomFontManager.resolveFontFamily(font, fallbackGlobalFont = "Default")
                }
                FilterChip(
                    selected = isSelected,
                    onClick = { defaultFontFamily = font },
                    leadingIcon = if (isUploadedCustom) {
                        {
                            Icon(
                                Icons.Default.AutoAwesome,
                                contentDescription = "Custom Font",
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    } else null,
                    label = { Text(font, fontFamily = resolvedFamily, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal) },
                    shape = RoundedCornerShape(16.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = PrimaryIndigo,
                        selectedLabelColor = Color.White
                    )
                )
            }
        }

        val activePreviewFamily = com.example.util.CustomFontManager.resolveFontFamily(
            defaultFontFamily,
            fallbackGlobalFont = defaultFontFamily
        )
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "ACTIVE GLOBAL FONT PREVIEW: ${defaultFontFamily.uppercase()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = PrimaryIndigo,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "$appName • Breaking Local Civic Updates & Community Voices",
                    fontFamily = activePreviewFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }
        }

        pendingDeleteFont?.let { targetFont ->
            AlertDialog(
                onDismissRequest = { pendingDeleteFont = null },
                title = { Text("Delete Custom Font?") },
                text = {
                    Text("Remove '${targetFont.name}' from Brand Kit? If it is currently active app-wide, typography will revert to Default.")
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val toDelete = targetFont
                            pendingDeleteFont = null
                            if (defaultFontFamily.equals(toDelete.name, ignoreCase = true)) {
                                defaultFontFamily = "Default"
                            }
                            onDeleteCustomFont?.invoke(toDelete, {}, {})
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) {
                        Text("Delete")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDeleteFont = null }) {
                        Text("Cancel")
                    }
                }
            )
        }

        OutlinedTextField(
            value = scrollingMarqueeText,
            onValueChange = { scrollingMarqueeText = it },
            label = { Text("Scrolling Right-to-Left Ticker Alert Text") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )

        OutlinedTextField(
            value = tagline,
            onValueChange = { tagline = it },
            label = { Text("App Tagline / Subtitle") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )

        OutlinedTextField(
            value = aboutText,
            onValueChange = { aboutText = it },
            label = { Text("About App Mission Description") },
            modifier = Modifier.fillMaxWidth().height(90.dp),
            shape = RoundedCornerShape(12.dp)
        )

        OutlinedTextField(
            value = helpEmail,
            onValueChange = { helpEmail = it },
            label = { Text("Newsroom & Help Email") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )

        OutlinedTextField(
            value = helpPhone,
            onValueChange = { helpPhone = it },
            label = { Text("Helpline Phone Number / WhatsApp") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )

        OutlinedTextField(
            value = helplineAddress,
            onValueChange = { helplineAddress = it },
            label = { Text("Physical Office / Newsroom Address") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )

        OutlinedTextField(
            value = secretPin,
            onValueChange = { if (it.length <= 6) secretPin = it },
            label = { Text("Secret Gateway 4-Digit PIN (Default: 7676)") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )

        OutlinedTextField(
            value = appVersion,
            onValueChange = { appVersion = it },
            label = { Text("Displayed App Version") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )

        // 📜 Admin Editable First-Time Login Terms & Conditions Note
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = SecondaryTeal.copy(alpha = 0.07f)),
            border = BorderStroke(1.dp, SecondaryTeal.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Description, contentDescription = null, tint = SecondaryTeal)
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "📜 Terms & Conditions Note",
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Displayed to first-time users before Google Sign-In",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    TextButton(
                        onClick = { termsAndConditionsNote = AppConfig.DEFAULT_TERMS_AND_CONDITIONS }
                    ) {
                        Text("Reset Default", fontSize = 11.sp)
                    }
                }

                OutlinedTextField(
                    value = termsAndConditionsNote,
                    onValueChange = { termsAndConditionsNote = it },
                    label = { Text("First-Time Login Terms & Conditions") },
                    placeholder = { Text("Enter terms & conditions users must accept before Google Sign-In...") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 140.dp, max = 220.dp)
                        .testTag("admin_terms_note_input"),
                    shape = RoundedCornerShape(12.dp)
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Button(
                        onClick = { triggerSave() },
                        colors = ButtonDefaults.buttonColors(containerColor = SecondaryTeal),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.testTag("admin_save_terms_button")
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Save Terms Note", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 🚀 In-App Update & Broadcast Release Manager
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = PrimaryIndigo.copy(alpha = 0.08f)),
            border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.RocketLaunch, contentDescription = null, tint = PrimaryIndigo)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("🚀 In-App Update & Release Manager", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    text = "When you make changes to the app, set the new version number, write release notes, and broadcast. All users will instantly get an in-app update notification with an update button!",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = latestVersion,
                    onValueChange = { latestVersion = it },
                    label = { Text("New Release Version (e.g. 2.6.0)") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )

                OutlinedTextField(
                    value = updateTitle,
                    onValueChange = { updateTitle = it },
                    label = { Text("Update Notification Headline") },
                    placeholder = { Text("New CityVoice Update Available!") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )

                OutlinedTextField(
                    value = updateNotes,
                    onValueChange = { updateNotes = it },
                    label = { Text("Release Notes / What's New") },
                    placeholder = { Text("• Added new features\n• Bug fixes") },
                    modifier = Modifier.fillMaxWidth().height(90.dp),
                    shape = RoundedCornerShape(12.dp)
                )

                var accessibilityError by remember { mutableStateOf<String?>(null) }
                var isCheckingLink by remember { mutableStateOf(false) }

                LaunchedEffect(updateApkUrl) {
                    if (updateApkUrl.isNotBlank()) {
                        isCheckingLink = true
                        accessibilityError = com.example.util.DriveUrlConverter.checkLinkAccessibility(updateApkUrl)
                        isCheckingLink = false
                    } else {
                        accessibilityError = null
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = updateApkUrl,
                        onValueChange = { updateApkUrl = it },
                        label = { Text("Uploaded APK Download URL (Drive / HTTPS)") },
                        placeholder = { Text("Paste Google Drive or HTTPS .apk link") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        isError = accessibilityError != null,
                        supportingText = if (isCheckingLink) {
                            { Text("Verifying link accessibility...", color = PrimaryIndigo) }
                        } else null,
                        trailingIcon = if (com.example.util.DriveUrlConverter.isDriveUrl(updateApkUrl)) {
                            {
                                Icon(
                                    imageVector = if (isCheckingLink) Icons.Default.Sync else Icons.Default.CloudSync,
                                    contentDescription = "Drive Link Detected",
                                    tint = if (accessibilityError != null) Color.Red else PrimaryIndigo,
                                    modifier = Modifier.clickable {
                                        updateApkUrl = com.example.util.DriveUrlConverter.convertToDirectDownload(updateApkUrl)
                                    }
                                )
                            }
                        } else null
                    )

                    if (com.example.util.DriveUrlConverter.isDriveUrl(updateApkUrl) && !updateApkUrl.contains("export=download")) {
                        Button(
                            onClick = {
                                updateApkUrl = com.example.util.DriveUrlConverter.convertToDirectDownload(updateApkUrl)
                            },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier.height(56.dp)
                        ) {
                            Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Auto-Link", fontSize = 11.sp)
                        }
                    }

                    if (updateApkUrl.isNotBlank()) {
                        IconButton(
                            onClick = { updateApkUrl = "" },
                            modifier = Modifier
                                .height(56.dp)
                                .width(48.dp)
                        ) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear APK URL", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                accessibilityError?.let { error ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(error, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                            }
                            if (error.contains("403")) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    "🔧 HOW TO FIX (Steps to resolve 403):\n" +
                                    "1. Go to your Google Drive and find the APK file.\n" +
                                    "2. Right-click the file and select 'Share'.\n" +
                                    "3. Under 'General access', change 'Restricted' to 'Anyone with the link'.\n" +
                                    "4. Click 'Done' and then click 'Auto-Link' here again.",
                                    style = MaterialTheme.typography.labelSmall,
                                    lineHeight = 14.sp
                                )
                            }
                        }
                    }
                }

                if (com.example.util.DriveUrlConverter.isDriveUrl(updateApkUrl) && updateApkUrl.contains("export=download") && accessibilityError == null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = SuccessGreen.copy(alpha = 0.1f),
                        border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = SuccessGreen, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Google Drive Direct Download Link Active & Public", style = MaterialTheme.typography.labelSmall, color = SuccessGreen)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Mandatory / Force Update", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                        Text("Users cannot dismiss until updated", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = isUpdateForce, onCheckedChange = { isUpdateForce = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val normalizedUrl = com.example.util.DriveUrlConverter.convertToDirectDownload(updateApkUrl.trim())
                            if (latestVersion.isBlank()) {
                                android.widget.Toast.makeText(
                                    localContext,
                                    "Enter the new release version before broadcasting.",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            } else if (!AppConfig.isValidUploadedApkUrl(normalizedUrl)) {
                                android.widget.Toast.makeText(
                                    localContext,
                                    "Please upload/paste a valid APK download URL (Google Drive or HTTPS .apk link) before broadcasting.",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            } else {
                                updateApkUrl = normalizedUrl
                                updateBroadcastActive = true
                                onSaveConfig(
                                    buildUpdatedConfig(
                                        overrideBroadcast = true,
                                        overrideApkUrl = normalizedUrl
                                    )
                                )
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Campaign, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Broadcast to Users", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }

                    if (updateBroadcastActive) {
                        OutlinedButton(
                            onClick = {
                                updateBroadcastActive = false
                                onSaveConfig(buildUpdatedConfig(overrideBroadcast = false))
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Stop Broadcast", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // ⛔ App Operational Status & Maintenance Toggle
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (isAppSuspended) Color.Red.copy(alpha = 0.08f) else SuccessGreen.copy(alpha = 0.08f)
            ),
            border = BorderStroke(1.dp, if (isAppSuspended) Color.Red.copy(alpha = 0.4f) else SuccessGreen.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (isAppSuspended) Icons.Default.Block else Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = if (isAppSuspended) Color.Red else SuccessGreen
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = if (isAppSuspended) "⛔ App Temporarily Suspended" else "🟢 App Status: LIVE & ONLINE",
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isAppSuspended) Color.Red else SuccessGreen
                            )
                            Text(
                                text = if (isAppSuspended) "App feed is locked for users with maintenance message" else "Normal operation - All users & reporters can access feed",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = isAppSuspended,
                        onCheckedChange = { newValue ->
                            isAppSuspended = newValue
                            if (newValue) {
                                isUpdateForce = false
                                updateBroadcastActive = false
                            }
                            onSaveConfig(
                                buildUpdatedConfig(
                                    overrideSuspended = newValue,
                                    overrideForce = if (newValue) false else isUpdateForce,
                                    overrideBroadcast = if (newValue) false else updateBroadcastActive
                                )
                            )
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.Red, checkedTrackColor = Color.Red.copy(alpha = 0.3f))
                    )
                }

                if (isAppSuspended) {
                    OutlinedTextField(
                        value = suspensionMessage,
                        onValueChange = { suspensionMessage = it },
                        label = { Text("Maintenance / Suspension Announcement") },
                        placeholder = { Text("App is temporarily undergoing scheduled maintenance...") },
                        modifier = Modifier.fillMaxWidth().height(88.dp),
                        shape = RoundedCornerShape(12.dp)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Button(
                        onClick = {
                            if (isAppSuspended) {
                                isUpdateForce = false
                                updateBroadcastActive = false
                            }
                            onSaveConfig(
                                buildUpdatedConfig(
                                    overrideSuspended = isAppSuspended,
                                    overrideForce = if (isAppSuspended) false else isUpdateForce,
                                    overrideBroadcast = if (isAppSuspended) false else updateBroadcastActive
                                )
                            )
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isAppSuspended) Color.Red else SuccessGreen
                        ),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(
                            if (isAppSuspended) Icons.Default.Block else Icons.Default.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            if (isAppSuspended) "Broadcast Suspension Now" else "Set App Active Now",
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Button(
            onClick = { triggerSave() },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Save Brand Kit & Settings", fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(30.dp))
    }
}
