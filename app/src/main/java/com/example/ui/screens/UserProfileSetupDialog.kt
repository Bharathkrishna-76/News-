package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.UserProfile
import com.example.ui.theme.PrimaryIndigo
import com.example.ui.theme.SuccessGreen

val KARNATAKA_DISTRICTS = listOf(
    "Bagalkote",
    "Ballari (Bellary)",
    "Belagavi (Belgaum)",
    "Bengaluru Urban",
    "Bengaluru Rural",
    "Bidar",
    "Chamarajanagara",
    "Chikkaballapura",
    "Chikkamagaluru",
    "Chitradurga",
    "Dakshina Kannada (Mangaluru)",
    "Davanagere",
    "Dharwad (Hubballi)",
    "Gadag",
    "Hassan",
    "Haveri",
    "Kalaburagi (Gulbarga)",
    "Kodagu (Madikeri)",
    "Kolar",
    "Koppal",
    "Mandya",
    "Mysuru (Mysore)",
    "Raichur",
    "Ramanagara",
    "Shivamogga (Shimoga)",
    "Tumakuru (Tumkur)",
    "Udupi",
    "Uttara Kannada (Karwar)",
    "Vijayapura (Bijapur)",
    "Vijayanagara (Hosapete)",
    "Yadgir",
    "Other / Out of State"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserProfileSetupDialog(
    userProfile: UserProfile,
    isFirstLaunch: Boolean = false,
    onDismiss: () -> Unit,
    onSaveProfile: (UserProfile) -> Unit
) {
    var displayName by remember(userProfile.id, userProfile.displayName) { mutableStateOf(userProfile.displayName) }
    var city by remember(userProfile.id, userProfile.city) { mutableStateOf(userProfile.city) }
    var district by remember(userProfile.id, userProfile.district) { mutableStateOf(userProfile.district) }
    var phoneNumber by remember(userProfile.id, userProfile.phoneNumber) { mutableStateOf(userProfile.phoneNumber) }
    val lockedEmail = userProfile.email.trim().lowercase()
    val isEmailLocked = lockedEmail.isNotBlank()
    var email by remember(userProfile.id, lockedEmail) { mutableStateOf(lockedEmail) }
    var showDistrictMenu by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = {
            if (!isFirstLaunch) {
                onDismiss()
            }
        },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (isFirstLaunch) Icons.Default.AccountCircle else Icons.Default.PersonPin,
                    contentDescription = null,
                    tint = PrimaryIndigo,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isFirstLaunch) "Welcome! Set Up Profile" else "Edit User Profile",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium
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
                    text = if (isFirstLaunch)
                        "Please select your district and enter your profile details once. Once submitted, your app will be ready to read local news and updates!"
                    else
                        "Update your personal details below. Changes are saved and updated immediately.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (errorMessage != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Red.copy(alpha = 0.1f),
                        border = BorderStroke(1.dp, Color.Red.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = errorMessage ?: "",
                            color = Color.Red,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it.take(100) },
                    label = { Text("Full Name *") },
                    leadingIcon = { Icon(Icons.Default.Person, contentDescription = null, tint = PrimaryIndigo) },
                    placeholder = { Text("Enter your name") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true
                )

                OutlinedTextField(
                    value = city,
                    onValueChange = { city = it.take(80) },
                    label = { Text("City / Town *") },
                    leadingIcon = { Icon(Icons.Default.LocationCity, contentDescription = null, tint = PrimaryIndigo) },
                    placeholder = { Text("e.g. Bengaluru, Mysuru, Mandya") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true
                )

                // Top-down District dropdown selector
                ExposedDropdownMenuBox(
                    expanded = showDistrictMenu,
                    onExpandedChange = { showDistrictMenu = !showDistrictMenu },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = district,
                        onValueChange = {
                            district = it
                            showDistrictMenu = true
                        },
                        label = { Text("District * (Select from list)") },
                        leadingIcon = { Icon(Icons.Default.Map, contentDescription = null, tint = PrimaryIndigo) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = showDistrictMenu) },
                        placeholder = { Text("Select your district") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(),
                        shape = RoundedCornerShape(12.dp),
                        singleLine = true
                    )

                    val filteredDistricts = remember(district) {
                        if (district.isBlank()) KARNATAKA_DISTRICTS
                        else KARNATAKA_DISTRICTS.filter { it.contains(district, ignoreCase = true) }
                    }

                    ExposedDropdownMenu(
                        expanded = showDistrictMenu,
                        onDismissRequest = { showDistrictMenu = false },
                        modifier = Modifier.heightIn(max = 240.dp)
                    ) {
                        if (filteredDistricts.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("Use custom: '$district'") },
                                onClick = { showDistrictMenu = false }
                            )
                        } else {
                            filteredDistricts.forEach { dist ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = dist,
                                            fontWeight = if (dist.equals(district, ignoreCase = true)) FontWeight.Bold else FontWeight.Normal,
                                            color = if (dist.equals(district, ignoreCase = true)) PrimaryIndigo else MaterialTheme.colorScheme.onSurface
                                        )
                                    },
                                    onClick = {
                                        district = dist
                                        showDistrictMenu = false
                                    }
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = phoneNumber,
                    onValueChange = { phoneNumber = it.take(30) },
                    label = { Text("Mobile Number *") },
                    leadingIcon = { Icon(Icons.Default.Phone, contentDescription = null, tint = PrimaryIndigo) },
                    placeholder = { Text("10-digit mobile number") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true
                )

                OutlinedTextField(
                    value = email,
                    onValueChange = { if (!isEmailLocked) email = it.take(150) },
                    readOnly = isEmailLocked,
                    label = { Text(if (isEmailLocked) "Google Account Email" else "Email ID *") },
                    leadingIcon = { Icon(Icons.Default.Email, contentDescription = null, tint = PrimaryIndigo) },
                    trailingIcon = if (isEmailLocked) {
                        { Icon(Icons.Default.Lock, contentDescription = "Locked to Google Account", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) }
                    } else null,
                    supportingText = if (isEmailLocked) {
                        { Text("Managed by your verified Google Account", style = MaterialTheme.typography.labelSmall) }
                    } else null,
                    placeholder = { Text("your.email@gmail.com") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val effectiveEmail = if (isEmailLocked) lockedEmail else email.trim().lowercase()
                    if (displayName.isBlank() || city.isBlank() || district.isBlank() || phoneNumber.isBlank() || effectiveEmail.isBlank()) {
                        errorMessage = "Please fill in all required fields (including selecting District)."
                        return@Button
                    }
                    val updated = userProfile.copy(
                        displayName = displayName.trim().take(100),
                        city = city.trim().take(80),
                        district = district.trim().take(80),
                        phoneNumber = phoneNumber.trim().take(30),
                        email = effectiveEmail.take(150)
                    )
                    onSaveProfile(updated)
                },
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isFirstLaunch) "Save & Open App" else "Save Profile",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }
        },
        dismissButton = {
            if (!isFirstLaunch) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Cancel")
                }
            }
        }
    )
}
