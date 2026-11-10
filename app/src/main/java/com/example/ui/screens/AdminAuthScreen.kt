package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminAuthScreen(
    viewModel: NewsViewModel,
    onAuthSuccess: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val credentialManager = remember { CredentialManager.create(context) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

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

                    Spacer(modifier = Modifier.height(24.dp))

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
                            isLoading = true
                            errorMessage = null
                            performGoogleSignIn(
                                context = context,
                                credentialManager = credentialManager,
                                scope = coroutineScope,
                                onAuthSuccess = {
                                    val user = Firebase.auth.currentUser
                                    val email = user?.email?.trim()?.lowercase() ?: ""
                                    val isAdmin = email == "echo.cloud76@gmail.com"
                                    
                                    coroutineScope.launch {
                                        if (isAdmin) {
                                            viewModel.loadUserProfile(user)
                                            showLoginNotification(context, "Administrator Logged In", "Welcome SuperAdmin (${user?.email})")
                                            isLoading = false
                                            onAuthSuccess()
                                        } else {
                                            try {
                                                val dbId = try { context.getString(R.string.firestore_database_id) } catch (_: Exception) { "" }
                                                val app = FirebaseApp.getInstance()
                                                val firestore = if (dbId.isNotBlank() && dbId != "(default)") {
                                                    FirebaseFirestore.getInstance(app, dbId)
                                                } else {
                                                    FirebaseFirestore.getInstance(app)
                                                }

                                                val uidDoc = firestore.collection("users").document(user?.uid ?: "").get().await()
                                                val userRole = uidDoc.getString("role").orEmpty()
                                                val isStaffInDoc = uidDoc.exists() && (userRole.equals("ADMIN", ignoreCase = true) || userRole.equals("REPORTER", ignoreCase = true))

                                                val inviteDocId = "invite_" + email.replace("@", "_at_").replace(".", "_")
                                                val inviteDoc = if (!isStaffInDoc) {
                                                    try { firestore.collection("users").document(inviteDocId).get().await() } catch (_: Exception) { null }
                                                } else null
                                                
                                                val emailQuery = if (!isStaffInDoc && (inviteDoc == null || !inviteDoc.exists())) {
                                                    try { firestore.collection("users").whereEqualTo("email", email).get().await() } catch (_: Exception) { null }
                                                } else null

                                                val incomingIntentUri = (context as? Activity)?.intent?.data
                                                val hasInviteUrl = incomingIntentUri?.scheme == "cityvoice" &&
                                                        incomingIntentUri.host == "invite" &&
                                                        (incomingIntentUri.getQueryParameter("email")?.equals(email, ignoreCase = true) == true || incomingIntentUri.getQueryParameter("token")?.isNotBlank() == true)

                                                val isInvitedInQuery = emailQuery != null && !emailQuery.isEmpty && emailQuery.documents.any { doc ->
                                                    val r = doc.getString("role").orEmpty()
                                                    r.equals("REPORTER", ignoreCase = true) || r.equals("ADMIN", ignoreCase = true) || doc.getString("status").equals("INVITED", ignoreCase = true)
                                                }

                                                val isWhitelisted = isStaffInDoc || (inviteDoc != null && inviteDoc.exists()) || isInvitedInQuery || hasInviteUrl
                                                
                                                if (isWhitelisted) {
                                                    viewModel.loadUserProfile(user)
                                                    showLoginNotification(context, "Newsroom Access Granted", "Welcome ${user?.displayName ?: "Reporter"} (${email})")
                                                    android.widget.Toast.makeText(context, "✅ Successfully Done! Logged in as ${if (isAdmin) "Administrator" else "Reporter"}.", android.widget.Toast.LENGTH_SHORT).show()
                                                    isLoading = false
                                                    onAuthSuccess()
                                                } else {
                                                    Firebase.auth.signOut()
                                                    isLoading = false
                                                    errorMessage = "🚫 Access Denied: Your Google account ($email) has not been invited by the Newsroom Administrator. Only official administrator invites can access the editorial desk. Contact echo.cloud76@gmail.com for access."
                                                }
                                            } catch (e: Exception) {
                                                Log.w("AdminAuth", "Auth check failed: ${e.message}")
                                                Firebase.auth.signOut()
                                                isLoading = false
                                                errorMessage = "Security verification failed: ${e.localizedMessage ?: "Account not authorized"}"
                                            }
                                        }
                                    }
                                },
                                onAuthError = { err ->
                                    isLoading = false
                                    errorMessage = err
                                },
                                onAuthCancelled = {
                                    isLoading = false
                                }
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("google_signin_button"),
                        enabled = !isLoading,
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

const val FALLBACK_WEB_CLIENT_ID = "852523969663-e8uu23rootk38f2ar7176r2flqcqbci0.apps.googleusercontent.com"

fun performGoogleSignIn(
    context: Context,
    credentialManager: CredentialManager,
    scope: CoroutineScope,
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit,
    onAuthCancelled: () -> Unit
) {
    val clientId = try {
        val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
        if (resId != 0) {
            val resStr = context.getString(resId)
            if (resStr.isNotBlank()) resStr else FALLBACK_WEB_CLIENT_ID
        } else {
            FALLBACK_WEB_CLIENT_ID
        }
    } catch (e: Exception) {
        FALLBACK_WEB_CLIENT_ID
    }

    if (clientId.isBlank()) {
        onAuthError("Google Sign-In configuration missing: default_web_client_id not found")
        return
    }

    val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
    val request = GetCredentialRequest.Builder().addCredentialOption(signInOption).build()

    scope.launch {
        try {
            val result = credentialManager.getCredential(context as Activity, request)
            val credential = result.credential
            if (credential is CustomCredential && credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val googleIdToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
                val authCredential = GoogleAuthProvider.getCredential(googleIdToken, null)
                Firebase.auth.signInWithCredential(authCredential).await()
                onAuthSuccess()
            } else {
                onAuthError("Unexpected credential type received")
            }
        } catch (e: GetCredentialCancellationException) {
            Log.w("Auth", "Google Sign-In flow cancelled or dismissed: ${e.message}", e)
            onAuthCancelled()
        } catch (e: Exception) {
            Log.e("Auth", "Google Sign-In failed", e)
            onAuthError(e.localizedMessage ?: "Sign in failed")
        }
    }
}

const val TYPE_GOOGLE_ID_TOKEN_CREDENTIAL = "com.google.android.libraries.identity.googleid.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL"

fun showLoginNotification(context: Context, title: String, message: String) {
    try {
        val channelId = "cityvoice_auth_alerts"
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = android.app.NotificationChannel(
                channelId,
                "Authentication Alerts",
                android.app.NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifies when reporters or admins log in"
            }
            notificationManager?.createNotificationChannel(channel)
        }

        val notification = androidx.core.app.NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(message)
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        notificationManager?.notify(1001, notification)
    } catch (e: Exception) {
        Log.i("Auth", "Notification skipped: ${e.message}")
    }
}
