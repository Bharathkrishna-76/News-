package com.example.ui.screens

import android.content.Context
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.viewmodel.NewsViewModel
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminAuthScreen(
    viewModel: NewsViewModel,
    onAuthSuccess: () -> Unit,
    onBack: () -> Unit
) {
    com.example.util.SecurityHelper.SecureScreenFlag()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val credentialManager = remember { CredentialManager.create(context) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val appConfig by viewModel.appConfig.collectAsState()
    val hasAcceptedTerms by viewModel.hasAcceptedTerms.collectAsState()
    var termsChecked by remember(hasAcceptedTerms) { mutableStateOf(hasAcceptedTerms) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Editorial & Admin Login") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("admin_back_button")) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.background,
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f)
                        )
                    )
                )
                .padding(padding),
            contentAlignment = Alignment.Center
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth(0.9f)
                    .padding(16.dp),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(20.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.AdminPanelSettings,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Text(
                        text = "Administrator & Reporter Gateway",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = "Sign in securely with Google. Your role (Administrator or Reporter/Editor) will be authenticated automatically via Firebase.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    if (!hasAcceptedTerms) {
                        val effectiveTerms = appConfig.termsAndConditionsNote.ifBlank {
                            com.example.model.AppConfig.DEFAULT_TERMS_AND_CONDITIONS
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "📜 Terms & Conditions",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 150.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    Text(
                                        text = effectiveTerms,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                                        lineHeight = 18.sp
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { termsChecked = !termsChecked }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = termsChecked,
                                        onCheckedChange = { termsChecked = it },
                                        modifier = Modifier.testTag("admin_terms_accept_checkbox")
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "I have read and accept the CityVoice Terms & Conditions.",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                    }

                    if (errorMessage != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = errorMessage!!,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                    }

                    Button(
                        onClick = {
                            if (!termsChecked) {
                                errorMessage = "Please read and accept the Terms & Conditions before continuing."
                                return@Button
                            }
                            viewModel.acceptTermsAndConditions()
                            isLoading = true
                            errorMessage = null
                            com.example.util.GoogleSignInHelper.signIn(
                                context = context,
                                credentialManager = credentialManager,
                                scope = coroutineScope,
                                onSuccess = { user ->
                                    val email = user.email?.trim()?.lowercase() ?: ""
                                    val isAdmin = user.isEmailVerified && email == "echo.cloud76@gmail.com"

                                    coroutineScope.launch {
                                        if (!user.isEmailVerified) {
                                            viewModel.logSecurityAuditEvent("UNAUTHORIZED_ADMIN_LOGIN", user.uid, "Unverified email rejected")
                                            viewModel.detachObserversBeforeSignOut()
                                            com.example.util.GoogleSignInHelper.signOutAsync(credentialManager, coroutineScope)
                                            isLoading = false
                                            errorMessage = "🚫 Access Denied: Your Google account email is not verified."
                                            return@launch
                                        }
                                        if (isAdmin) {
                                            viewModel.loadUserProfile(user)
                                            viewModel.logSecurityAuditEvent("ADMIN_LOGIN", user.uid, "SuperAdmin authenticated")
                                            showLoginNotification(context, "Administrator Logged In", "Welcome SuperAdmin (${user.email})")
                                            isLoading = false
                                            onAuthSuccess()
                                        } else {
                                            try {
                                                val dbId = context.getString(R.string.firestore_database_id).trim()
                                                val app = FirebaseApp.getInstance()
                                                val firestore = FirebaseFirestore.getInstance(app, dbId)

                                                val uidDoc = firestore.collection("users").document(user.uid).get().await()
                                                val userRole = uidDoc.getString("role").orEmpty()
                                                val isDocActive = uidDoc.getBoolean("isActive") ?: true
                                                val docStatus = uidDoc.getString("status").orEmpty()
                                                val licenseExpires = uidDoc.getLong("licenseExpiresAtMillis") ?: 0L
                                                val isLicenseExpiredNow = licenseExpires > 0L && System.currentTimeMillis() > licenseExpires
                                                val isBlockedStaff = uidDoc.exists() && (
                                                    !isDocActive ||
                                                        isLicenseExpiredNow ||
                                                        docStatus.equals("BLOCKED", ignoreCase = true) ||
                                                        docStatus.equals("EXPIRED", ignoreCase = true)
                                                    )
                                                val isStaffInDoc = uidDoc.exists() && !isBlockedStaff &&
                                                    (userRole.equals("ADMIN", ignoreCase = true) || userRole.equals("REPORTER", ignoreCase = true))

                                                val inviteDocId = "invite_" + email.replace("@", "_at_").replace(".", "_")
                                                val inviteDoc = if (!isStaffInDoc && !isBlockedStaff) {
                                                    try { firestore.collection("users").document(inviteDocId).get().await() } catch (_: Exception) { null }
                                                } else null
                                                val isValidInviteDoc = inviteDoc != null && inviteDoc.exists() &&
                                                    (inviteDoc.getBoolean("isActive") ?: true) &&
                                                    (inviteDoc.getString("role").equals("REPORTER", ignoreCase = true) || inviteDoc.getString("role").equals("ADMIN", ignoreCase = true))

                                                val emailQuery = if (!isStaffInDoc && !isBlockedStaff && !isValidInviteDoc) {
                                                    try { firestore.collection("users").whereEqualTo("email", email).get().await() } catch (_: Exception) { null }
                                                } else null

                                                val isInvitedInQuery = emailQuery != null && !emailQuery.isEmpty && emailQuery.documents.any { doc ->
                                                    val r = doc.getString("role").orEmpty()
                                                    val active = doc.getBoolean("isActive") ?: true
                                                    active && (r.equals("REPORTER", ignoreCase = true) || r.equals("ADMIN", ignoreCase = true)) &&
                                                        doc.getString("status").equals("INVITED", ignoreCase = true)
                                                }

                                                val isWhitelisted = isStaffInDoc || isValidInviteDoc || isInvitedInQuery

                                                if (isWhitelisted) {
                                                    viewModel.loadUserProfile(user)
                                                    viewModel.logSecurityAuditEvent("REPORTER_LOGIN", user.uid, "Verified editorial login")
                                                    showLoginNotification(context, "Newsroom Access Granted", "Welcome ${user.displayName ?: "Reporter"} ($email)")
                                                    android.widget.Toast.makeText(context, "✅ Successfully Done! Logged in as Reporter.", android.widget.Toast.LENGTH_SHORT).show()
                                                    isLoading = false
                                                    onAuthSuccess()
                                                } else if (isBlockedStaff) {
                                                    viewModel.logSecurityAuditEvent("BLOCKED_STAFF_LOGIN_ATTEMPT", user.uid, "Blocked or expired editorial account")
                                                    viewModel.detachObserversBeforeSignOut()
                                                    com.example.util.GoogleSignInHelper.signOutAsync(credentialManager, coroutineScope)
                                                    isLoading = false
                                                    errorMessage = "⛔ Account Suspended / Expired: Your editorial access for $email is currently inactive. Contact echo.cloud76@gmail.com to renew."
                                                } else {
                                                    viewModel.logSecurityAuditEvent("UNAUTHORIZED_ADMIN_LOGIN", user.uid, "Non-invited account attempted admin portal")
                                                    viewModel.detachObserversBeforeSignOut()
                                                    com.example.util.GoogleSignInHelper.signOutAsync(credentialManager, coroutineScope)
                                                    isLoading = false
                                                    errorMessage = "🚫 Access Denied: Your Google account ($email) has not been invited by the Newsroom Administrator. Only official administrator invites can access the editorial desk. Contact echo.cloud76@gmail.com for access."
                                                }
                                            } catch (e: Exception) {
                                                Log.w("AdminAuth", "Auth check failed: ${e.message}")
                                                viewModel.detachObserversBeforeSignOut()
                                                com.example.util.GoogleSignInHelper.signOutAsync(credentialManager, coroutineScope)
                                                isLoading = false
                                                errorMessage = "Security verification failed: ${e.localizedMessage ?: "Account not authorized"}"
                                            }
                                        }
                                    }
                                },
                                onError = { err ->
                                    isLoading = false
                                    errorMessage = err
                                },
                                onCancelled = {
                                    isLoading = false
                                }
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("google_signin_button"),
                        enabled = !isLoading && termsChecked,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), color = Color.White, strokeWidth = 2.dp)
                        } else {
                            Text("Sign in with Google", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                    }
                }
            }
        }
    }
}

fun showLoginNotification(context: Context, title: String, message: String) {
    try {
        com.example.util.AppNotificationHelper.showAuthNotification(context, title, message)
    } catch (e: Exception) {
        Log.i("Auth", "Notification skipped: ${e.message}")
    }
}
