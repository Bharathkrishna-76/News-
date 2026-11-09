package com.example.ui.screens

import android.content.Intent
import android.net.Uri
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
    val clipboardManager = LocalClipboardManager.current
    val articles by viewModel.articles.collectAsState()
    val reporters by viewModel.reportersList.collectAsState()
    val allComments by viewModel.allComments.collectAsState()
    val appConfig by viewModel.appConfig.collectAsState()
    val currentUserProfile by viewModel.currentUserProfile.collectAsState()
    val currentUser = Firebase.auth.currentUser

    val defaultAppLink = "https://drive.usercontent.google.com/download?id=1TMXOx9e-Q7UL82LgOVQLevLIc9VmaIP7&confirm=t&export=download"
    val invitationAppLink = appConfig.updateApkUrl.ifBlank { defaultAppLink }

    // Admin vs Reporter role check - ONLY echo.cloud76 is Admin
    val isAdmin = currentUser?.email.equals("echo.cloud76@gmail.com", ignoreCase = true)
    val isDeactivated = currentUserProfile != null && !currentUserProfile!!.isActive && !isAdmin
    val isExpired = currentUserProfile != null && currentUserProfile!!.isLicenseExpired && !isAdmin

    var selectedAdminTab by remember { mutableIntStateOf(0) } // 0: Reports, 1: Reporters, 2: Comments, 3: App Branding
    var showAddDialog by remember { mutableStateOf(false) }
    var showInviteDialog by remember { mutableStateOf(false) }
    var activeInviteProfile by remember { mutableStateOf<UserProfile?>(null) }
    var editingArticle by remember { mutableStateOf<NewsArticle?>(null) }
    var renewingReporter by remember { mutableStateOf<UserProfile?>(null) }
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
        val mailText = """
            Hello ${profile.displayName},

            You have been assigned the role of ${profile.role} with ${profile.licenseDays} days of validity on CityVoice.

            🔗 Step 1: Download & Install App
            $invitationAppLink

            🔑 Step 2: Instant Activation Link (Tap after installing app):
            $directInviteLink

            Instructions:
            1. Install CityVoice from the download link above.
            2. Open the app and tap the Activation Link or sign in with Google using '${profile.email}'.
            3. Your assigned role (${profile.role}) will be automatically authenticated via Firebase.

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
        val shareText = """
            📰 CityVoice Newsroom Invitation: ${profile.role}
            Hello ${profile.displayName}, you have been assigned ${profile.role} access (${profile.licenseDays} Days)!

            📥 1. Download App:
            $invitationAppLink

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
                                    text = if (isAdmin) "Administrator Portal" else "Reporter Studio",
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
                            Firebase.auth.signOut()
                            onSignOut()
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
            if (!isDeactivated && !isExpired && (selectedAdminTab == 0 || !isAdmin)) {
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
                                        Firebase.auth.signOut()
                                        onSignOut()
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                                ) {
                                    Text("Sign Out")
                                }
                            }
                        }
                    }
                }
                isDeactivated || (currentUserProfile == null && !isAdmin) -> {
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
                                    Firebase.auth.signOut()
                                    onSignOut()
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
                        TabRow(
                            selectedTabIndex = selectedAdminTab,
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
                                text = { Text("Branding", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) },
                                icon = { Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            )
                        }
                    } else {
                        // Reporter view tabs: News & Comments Feedback
                        TabRow(
                            selectedTabIndex = selectedAdminTab.coerceAtMost(1),
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = PrimaryIndigo
                        ) {
                            Tab(
                                selected = selectedAdminTab == 0,
                                onClick = { selectedAdminTab = 0 },
                                text = { Text("My News Stories", fontWeight = FontWeight.SemiBold) },
                                icon = { Icon(Icons.Default.Article, contentDescription = null, modifier = Modifier.size(18.dp)) }
                            )
                            Tab(
                                selected = selectedAdminTab == 1,
                                onClick = { selectedAdminTab = 1 },
                                text = { Text("Comments & Feedback (${allComments.size})", fontWeight = FontWeight.SemiBold) },
                                icon = { Icon(Icons.Default.QuestionAnswer, contentDescription = null, modifier = Modifier.size(18.dp)) }
                            )
                        }
                    }

                    // Content View
                    if (isAdmin) {
                        when (selectedAdminTab) {
                            0 -> AdminReportsListTab(
                                articles = articles,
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
                                            snackbarMessage = if (isActive) "${user.displayName} Activated" else "${user.displayName} Blocked"
                                        },
                                        onError = { snackbarMessage = it }
                                    )
                                },
                                onPromoteAdmin = { user ->
                                    viewModel.updateReporterRole(
                                        user.id,
                                        UserRole.ADMIN.name,
                                        onSuccess = { snackbarMessage = "${user.displayName} promoted to Admin" },
                                        onError = { snackbarMessage = it }
                                    )
                                },
                                onRenewLicense = { user ->
                                    renewingReporter = user
                                },
                                onDeleteReporter = { user ->
                                    viewModel.deleteReporter(
                                        user.id,
                                        onSuccess = { snackbarMessage = "${user.displayName} deleted. They cannot login until re-invited." },
                                        onError = { snackbarMessage = it }
                                    )
                                }
                            )
                            2 -> AdminCommentsModerationTab(
                                comments = allComments,
                                onDeleteComment = { commentId ->
                                    viewModel.deleteComment(
                                        commentId,
                                        onSuccess = { snackbarMessage = "Comment removed" },
                                        onError = { snackbarMessage = it }
                                    )
                                }
                            )
                            3 -> AdminAppConfigTab(
                                appConfig = appConfig,
                                onSaveConfig = { updatedConfig ->
                                    viewModel.updateAppConfig(
                                        updatedConfig,
                                        onSuccess = { snackbarMessage = "App Branding & Settings Saved!" },
                                        onError = { snackbarMessage = it }
                                    )
                                }
                            )
                        }
                    } else {
                        when (selectedAdminTab) {
                            0 -> AdminReportsListTab(
                                articles = articles,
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
                            else -> AdminCommentsModerationTab(
                                comments = allComments,
                                onDeleteComment = { commentId ->
                                    viewModel.deleteComment(
                                        commentId,
                                        onSuccess = { snackbarMessage = "Comment removed" },
                                        onError = { snackbarMessage = it }
                                    )
                                }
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
            onSave = { newArticle ->
                viewModel.addArticle(
                    newArticle,
                    onSuccess = {
                        showAddDialog = false
                        snackbarMessage = "Report published successfully!"
                    },
                    onError = { err -> snackbarMessage = err }
                )
            }
        )
    }

    editingArticle?.let { article ->
        ArticleEditorDialog(
            article = article,
            viewModel = viewModel,
            onDismiss = { editingArticle = null },
            onSave = { updated ->
                viewModel.updateArticle(
                    updated,
                    onSuccess = {
                        editingArticle = null
                        snackbarMessage = "Report updated successfully!"
                    },
                    onError = { err -> snackbarMessage = err }
                )
            }
        )
    }

    renewingReporter?.let { target ->
        var renewDays by remember { mutableStateOf("30") }
        AlertDialog(
            onDismissRequest = { renewingReporter = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Autorenew, contentDescription = null, tint = PrimaryIndigo)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Renew Reporter License", fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Renew validity license for ${target.displayName} (${target.email}).")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("7", "30", "90", "365").forEach { days ->
                            FilterChip(
                                selected = renewDays == days,
                                onClick = { renewDays = days },
                                label = { Text("$days Days", fontSize = 11.sp) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = renewDays,
                        onValueChange = { if (it.all { c -> c.isDigit() }) renewDays = it },
                        label = { Text("Days to Add") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val daysInt = renewDays.toIntOrNull() ?: 30
                        viewModel.renewReporterLicense(
                            userId = target.id,
                            days = daysInt,
                            onSuccess = {
                                renewingReporter = null
                                snackbarMessage = "License renewed for ${target.displayName} by $daysInt days!"
                            },
                            onError = { snackbarMessage = it }
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo)
                ) {
                    Text("Renew & Activate")
                }
            },
            dismissButton = {
                TextButton(onClick = { renewingReporter = null }) {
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
    var selectedRole by remember { mutableStateOf(UserRole.REPORTER.name) }
    var validityDaysText by remember { mutableStateOf("30") }
    var emailError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.PersonAdd, contentDescription = null, tint = PrimaryIndigo)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Invite News Reporter", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Enter the Google / Gmail ID of the reporter. When they sign into the app with Google Auth, their reporter role and validity license will activate automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = email,
                    onValueChange = {
                        email = it
                        emailError = null
                    },
                    label = { Text("Gmail / Google Email Address") },
                    placeholder = { Text("reporter@gmail.com") },
                    isError = emailError != null,
                    supportingText = emailError?.let { { Text(it, color = MaterialTheme.colorScheme.error) } },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Reporter Display Name") },
                    placeholder = { Text("Rahul Sharma") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )

                // License validity days selector
                Text("License Validity Period", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val presets = listOf("7" to "7 Days", "30" to "30 Days", "90" to "90 Days", "365" to "1 Year")
                    presets.forEach { (days, label) ->
                        FilterChip(
                            selected = validityDaysText == days,
                            onClick = { validityDaysText = days },
                            label = { Text(label, fontSize = 11.sp) }
                        )
                    }
                }

                OutlinedTextField(
                    value = validityDaysText,
                    onValueChange = { if (it.all { char -> char.isDigit() }) validityDaysText = it },
                    label = { Text("Custom Validity (Days)") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )

                Text("Assign Role Permissions", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilterChip(
                        selected = selectedRole == UserRole.REPORTER.name,
                        onClick = { selectedRole = UserRole.REPORTER.name },
                        label = { Text("Reporter") },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = selectedRole == UserRole.ADMIN.name,
                        onClick = { selectedRole = UserRole.ADMIN.name },
                        label = { Text("Admin") },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanEmail = email.trim().lowercase()
                    val daysInt = validityDaysText.toIntOrNull() ?: 30
                    if (cleanEmail.isBlank() || !cleanEmail.contains("@")) {
                        emailError = "Please enter a valid Gmail address"
                    } else if (existingReporters.any { it.email.trim().equals(cleanEmail, ignoreCase = true) }) {
                        emailError = "Duplicate copy not allowed! This reporter is already invited or registered."
                    } else {
                        onInvite(cleanEmail, name.ifBlank { "News Reporter" }, selectedRole, daysInt)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Invite & Share")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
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
                items(filteredComments, key = { it.id }) { comment ->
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
    onEdit: (NewsArticle) -> Unit,
    onDelete: (NewsArticle) -> Unit,
    onAddNew: () -> Unit
) {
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
            Column {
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

        Spacer(modifier = Modifier.height(12.dp))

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
                items(articles, key = { it.id }) { article ->
                    AdminReportItemCard(
                        article = article,
                        onEdit = { onEdit(article) },
                        onDelete = { onDelete(article) }
                    )
                }
            }
        }
    }
}

@Composable
fun AdminReportItemCard(
    article: NewsArticle,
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
                }

                val thumb = article.effectiveThumbnail
                if (thumb.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(RoundedCornerShape(12.dp))
                    ) {
                        AsyncImage(
                            model = thumb,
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
                    text = "Reporter & Editor Management",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Invite Google Auth reporters, set license validity days, or renew expired licenses",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = "Refresh Reporters",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Button(
                    onClick = onInviteClick,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo)
                ) {
                    Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Invite")
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (reporters.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text("No registered reporters yet. Tap '+ Invite' to add a Google Auth reporter.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 80.dp)
            ) {
                items(reporters, key = { it.id }) { reporter ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (reporter.isInvited) AccentAmber.copy(alpha = 0.18f)
                                                else if (reporter.isLicenseExpired) Color.Red.copy(alpha = 0.18f)
                                                else if (reporter.isActive) PrimaryIndigo.copy(alpha = 0.15f)
                                                else Color.Red.copy(alpha = 0.15f)
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = if (reporter.isAdmin) Icons.Default.Shield 
                                                else if (reporter.isInvited) Icons.Default.MailOutline 
                                                else if (reporter.isLicenseExpired) Icons.Default.HourglassDisabled
                                                else Icons.Default.Person,
                                            contentDescription = null,
                                            tint = if (reporter.isInvited) AccentAmber else if (reporter.isLicenseExpired) Color.Red else if (reporter.isActive) PrimaryIndigo else Color.Red,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = reporter.displayName.ifBlank { "Journalist" },
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Badge(
                                                containerColor = if (reporter.isInvited) AccentAmber.copy(alpha = 0.2f)
                                                else if (reporter.isLicenseExpired) Color.Red.copy(alpha = 0.2f)
                                                else if (reporter.isActive) SuccessGreen.copy(alpha = 0.2f)
                                                else Color.Red.copy(alpha = 0.2f)
                                            ) {
                                                Text(
                                                    text = if (reporter.isInvited) "INVITED" 
                                                        else if (reporter.isLicenseExpired) "EXPIRED" 
                                                        else if (reporter.isActive) "ACTIVE" 
                                                        else "BLOCKED",
                                                    color = if (reporter.isInvited) AccentAmber else if (reporter.isLicenseExpired) Color.Red else if (reporter.isActive) SuccessGreen else Color.Red,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 4.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = reporter.email,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (!reporter.isAdmin) {
                                            Text(
                                                text = if (reporter.isLicenseExpired) "⚠️ License Expired (0 Days Remaining)" 
                                                    else "⏳ License: ${reporter.daysRemaining} days remaining",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (reporter.isLicenseExpired) Color.Red else SecondaryTeal,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }

                                // Actions
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (reporter.isInvited) {
                                        IconButton(onClick = { onShareInvite(reporter) }, modifier = Modifier.size(48.dp)) {
                                            Icon(Icons.Default.Share, contentDescription = "Share Invite Link", tint = PrimaryIndigo, modifier = Modifier.size(24.dp))
                                        }
                                    }

                                    if (!reporter.isAdmin) {
                                        OutlinedButton(
                                            onClick = { onRenewLicense(reporter) },
                                            shape = RoundedCornerShape(12.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                            modifier = Modifier.height(48.dp)
                                        ) {
                                            Icon(Icons.Default.Autorenew, contentDescription = null, modifier = Modifier.size(20.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Renew", fontSize = 14.sp)
                                        }

                                        IconButton(
                                            onClick = { onDeleteReporter(reporter) },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = "Delete Reporter",
                                                tint = Color.Red,
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }
                                    }

                                    if (reporter.isActive) {
                                        OutlinedButton(
                                            onClick = { onToggleStatus(reporter, false) },
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.Red),
                                            shape = RoundedCornerShape(12.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                            modifier = Modifier.height(48.dp)
                                        ) {
                                            Text("Block", fontSize = 14.sp)
                                        }
                                    } else {
                                        Button(
                                            onClick = { onToggleStatus(reporter, true) },
                                            colors = ButtonDefaults.buttonColors(containerColor = SuccessGreen),
                                            shape = RoundedCornerShape(12.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                            modifier = Modifier.height(48.dp)
                                        ) {
                                            Text("Activate", fontSize = 14.sp)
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
fun AdminAppConfigTab(
    appConfig: AppConfig,
    onSaveConfig: (AppConfig) -> Unit
) {
    var appName by remember(appConfig) { mutableStateOf(appConfig.appName) }
    var tagline by remember(appConfig) { mutableStateOf(appConfig.tagline) }
    var aboutText by remember(appConfig) { mutableStateOf(appConfig.aboutText) }
    var helpEmail by remember(appConfig) { mutableStateOf(appConfig.helpContactEmail) }
    var helpPhone by remember(appConfig) { mutableStateOf(appConfig.helpContactPhone) }
    var helplineAddress by remember(appConfig) { mutableStateOf(appConfig.helplineAddress) }
    var secretPin by remember(appConfig) { mutableStateOf(appConfig.secretPin) }
    var appVersion by remember(appConfig) { mutableStateOf(appConfig.appVersion) }
    var customLogoUrl by remember(appConfig) { mutableStateOf(appConfig.customLogoUrl) }
    var defaultFontFamily by remember(appConfig) { mutableStateOf(appConfig.defaultFontFamily) }
    var scrollingMarqueeText by remember(appConfig) { mutableStateOf(appConfig.scrollingMarqueeText) }
    var latestVersion by remember(appConfig) { mutableStateOf(appConfig.latestVersion) }
    var updateTitle by remember(appConfig) { mutableStateOf(appConfig.updateTitle) }
    var updateNotes by remember(appConfig) { mutableStateOf(appConfig.updateNotes) }
    var updateApkUrl by remember(appConfig) { mutableStateOf(appConfig.updateApkUrl) }
    var isUpdateForce by remember(appConfig) { mutableStateOf(appConfig.isUpdateForce) }
    var updateBroadcastActive by remember(appConfig) { mutableStateOf(appConfig.updateBroadcastActive) }
    var isAppSuspended by remember(appConfig) { mutableStateOf(appConfig.isAppSuspended) }
    var suspensionMessage by remember(appConfig) { mutableStateOf(appConfig.suspensionMessage) }

    val fontsList = listOf("Default", "Kannada", "Anek Kannada", "Noto Serif Kannada", "Hubballi", "Baloo", "Poppins", "Playfair", "Roboto Mono", "Serif", "Monospace", "Cursive")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "🎨 Brand Kit & Newsroom Configuration",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Customize app icon branding, default typography fonts, marquee ticker message, and gateway PIN",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedTextField(
            value = appName,
            onValueChange = { appName = it },
            label = { Text("App Name (Branding)") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )

        OutlinedTextField(
            value = customLogoUrl,
            onValueChange = { customLogoUrl = it },
            label = { Text("Custom 10-Second Secret Logo URL (Brand Kit Icon)") },
            placeholder = { Text("https://...") },
            supportingText = { Text("This logo is shown in the top header and held for 10 seconds to access the secret gateway.") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )

        // Logo Presets and Live Preview
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                modifier = Modifier.size(54.dp),
                shape = RoundedCornerShape(14.dp),
                color = PrimaryIndigo,
                shadowElevation = 3.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (customLogoUrl.isNotBlank()) {
                        AsyncImage(
                            model = customLogoUrl,
                            contentDescription = "Preview",
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(Icons.Default.Campaign, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text("Select Quick Icon Preset:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState())
                ) {
                    val presets = listOf(
                        "News Hub" to "https://images.unsplash.com/photo-1585829365295-ab7cd400c167?w=120&auto=format&fit=crop&q=80",
                        "Metro Press" to "https://images.unsplash.com/photo-1504711434969-e33886168f5c?w=120&auto=format&fit=crop&q=80",
                        "Golden Mic" to "https://images.unsplash.com/photo-1590602847861-f357a9332bbc?w=120&auto=format&fit=crop&q=80",
                        "Clear (Default)" to ""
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

        Text("Default Global Typography Font", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            fontsList.forEach { font ->
                val isSelected = defaultFontFamily.equals(font, ignoreCase = true)
                val resolvedFamily = when (font.lowercase()) {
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
                    onClick = { defaultFontFamily = font },
                    label = { Text(font, fontFamily = resolvedFamily, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal) },
                    shape = RoundedCornerShape(16.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = PrimaryIndigo,
                        selectedLabelColor = Color.White
                    )
                )
            }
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
                        label = { Text("APK / App Download URL") },
                        placeholder = { Text("https://...") },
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

                    if (com.example.util.DriveUrlConverter.isDriveUrl(updateApkUrl) && !updateApkUrl.contains("uc?export=download")) {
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

                if (com.example.util.DriveUrlConverter.isDriveUrl(updateApkUrl) && updateApkUrl.contains("uc?export=download") && accessibilityError == null) {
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
                            val updated = appConfig.copy(
                                appName = appName,
                                tagline = tagline,
                                aboutText = aboutText,
                                helpContactEmail = helpEmail,
                                helpContactPhone = helpPhone,
                                helplineAddress = helplineAddress,
                                secretPin = secretPin,
                                appVersion = appVersion,
                                customLogoUrl = customLogoUrl,
                                defaultFontFamily = defaultFontFamily,
                                scrollingMarqueeText = scrollingMarqueeText,
                                latestVersion = latestVersion,
                                updateTitle = updateTitle,
                                updateNotes = updateNotes,
                                updateApkUrl = updateApkUrl,
                                isUpdateForce = isUpdateForce,
                                updateBroadcastActive = true,
                                isAppSuspended = isAppSuspended,
                                suspensionMessage = suspensionMessage
                            )
                            onSaveConfig(updated)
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
                                val updated = appConfig.copy(
                                    appName = appName,
                                    tagline = tagline,
                                    aboutText = aboutText,
                                    helpContactEmail = helpEmail,
                                    helpContactPhone = helpPhone,
                                    helplineAddress = helplineAddress,
                                    secretPin = secretPin,
                                    appVersion = appVersion,
                                    customLogoUrl = customLogoUrl,
                                    defaultFontFamily = defaultFontFamily,
                                    scrollingMarqueeText = scrollingMarqueeText,
                                    latestVersion = latestVersion,
                                    updateTitle = updateTitle,
                                    updateNotes = updateNotes,
                                    updateApkUrl = updateApkUrl,
                                    isUpdateForce = isUpdateForce,
                                    updateBroadcastActive = false,
                                    isAppSuspended = isAppSuspended,
                                    suspensionMessage = suspensionMessage
                                )
                                onSaveConfig(updated)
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
                        onCheckedChange = { isAppSuspended = it },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.Red, checkedTrackColor = Color.Red.copy(alpha = 0.3f))
                    )
                }

                if (isAppSuspended) {
                    OutlinedTextField(
                        value = suspensionMessage,
                        onValueChange = { suspensionMessage = it },
                        label = { Text("Maintenance / Suspension Announcement") },
                        placeholder = { Text("App is temporarily undergoing scheduled maintenance...") },
                        modifier = Modifier.fillMaxWidth().height(80.dp),
                        shape = RoundedCornerShape(12.dp)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Button(
                        onClick = {
                            val updated = appConfig.copy(
                                appName = appName,
                                tagline = tagline,
                                aboutText = aboutText,
                                helpContactEmail = helpEmail,
                                helpContactPhone = helpPhone,
                                helplineAddress = helplineAddress,
                                secretPin = secretPin,
                                appVersion = appVersion,
                                customLogoUrl = customLogoUrl,
                                defaultFontFamily = defaultFontFamily,
                                scrollingMarqueeText = scrollingMarqueeText,
                                latestVersion = latestVersion,
                                updateTitle = updateTitle,
                                updateNotes = updateNotes,
                                updateApkUrl = updateApkUrl,
                                isUpdateForce = isUpdateForce,
                                updateBroadcastActive = updateBroadcastActive,
                                isAppSuspended = isAppSuspended,
                                suspensionMessage = suspensionMessage
                            )
                            onSaveConfig(updated)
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
            onClick = {
                val updated = appConfig.copy(
                    appName = appName,
                    tagline = tagline,
                    aboutText = aboutText,
                    helpContactEmail = helpEmail,
                    helpContactPhone = helpPhone,
                    helplineAddress = helplineAddress,
                    secretPin = secretPin,
                    appVersion = appVersion,
                    customLogoUrl = customLogoUrl,
                    defaultFontFamily = defaultFontFamily,
                    scrollingMarqueeText = scrollingMarqueeText,
                    latestVersion = latestVersion,
                    updateTitle = updateTitle,
                    updateNotes = updateNotes,
                    updateApkUrl = updateApkUrl,
                    isUpdateForce = isUpdateForce,
                    updateBroadcastActive = updateBroadcastActive,
                    isAppSuspended = isAppSuspended,
                    suspensionMessage = suspensionMessage
                )
                onSaveConfig(updated)
            },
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
