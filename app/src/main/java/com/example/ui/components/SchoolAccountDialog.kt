package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.FundSourceDefaults
import com.example.data.model.FundSourceModel
import com.example.data.model.SchoolProfile
import com.example.data.model.UserAccountSession
import com.example.data.model.UserRole
import com.example.data.repository.GoogleSheetsSyncRepository
import com.example.ui.screens.AboutScreen

@Composable
fun SchoolAccountDialog(
    schoolProfile: SchoolProfile,
    userSession: UserAccountSession,
    deviceRoleLock: String = "ALL",
    googleSheetsUrl: String,
    spreadsheetDocUrl: String = "",
    customFundSources: List<FundSourceModel> = FundSourceDefaults.DEFAULT_FUND_MODELS,
    onDismiss: () -> Unit,
    onLoginAccount: (UserRole, String, String) -> Boolean,
    onSetDeviceRoleLock: (String) -> Unit = {},
    onUpdateProfile: (SchoolProfile) -> Unit,
    onOpenGoogleSheetsSetup: () -> Unit = {},
    onSaveGoogleSheetsUrl: (String, String) -> Unit = { _, _ -> },
    onUpdatePin: (UserRole, String) -> Unit,
    onUpdateFundSources: (List<FundSourceModel>) -> Unit = {},
    onRenameFundSource: (oldName: String, newName: String) -> Unit = { _, _ -> },
    onSyncAllToGoogleSheets: () -> Unit = {},
    onFetchFromGoogleSheets: () -> Unit = {},
    onExportJsonFile: () -> Unit = {},
    onBackupData: (android.net.Uri) -> Unit = {},
    onRestoreData: (android.net.Uri) -> Unit = {}
) {
    val context = LocalContext.current
    var selectedTab by remember { mutableStateOf(0) } // 0: Login, 1: Profil, 2: Pos Dana, 3: Info

    val backupLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        uri?.let { onBackupData(it) }
    }

    val restoreLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { onRestoreData(it) }
    }

    // Login Form State
    var selectedRoleToLogin by remember { mutableStateOf(userSession.role) }
    var loginNameInput by remember(selectedRoleToLogin, schoolProfile) {
        mutableStateOf(if (selectedRoleToLogin == UserRole.BENDAHARA) schoolProfile.bendaharaName else schoolProfile.kepalaSekolahName)
    }
    var pinInput by remember { mutableStateOf("") }
    var isChangingPin by remember { mutableStateOf(false) }
    var newPinInput by remember { mutableStateOf("") }

    // School Profile Edit State
    var editSchoolName by remember(schoolProfile) { mutableStateOf(schoolProfile.schoolName) }
    var editNpsn by remember(schoolProfile) { mutableStateOf(schoolProfile.npsn) }
    var editAddress by remember(schoolProfile) { mutableStateOf(schoolProfile.address) }
    var editKepsekName by remember(schoolProfile) { mutableStateOf(schoolProfile.kepalaSekolahName) }
    var editKepsekNip by remember(schoolProfile) { mutableStateOf(schoolProfile.kepalaSekolahNip) }
    var editBendaharaName by remember(schoolProfile) { mutableStateOf(schoolProfile.bendaharaName) }
    var editBendaharaNip by remember(schoolProfile) { mutableStateOf(schoolProfile.bendaharaNip) }

    // Fund Sources Edit State
    var fundSourceListState by remember(customFundSources) { mutableStateOf(customFundSources.toList()) }
    var newFundSourceInput by remember { mutableStateOf("") }
    var isNewFundSecret by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(userSession.role) {
        if (userSession.role != UserRole.KEPALA_SEKOLAH) {
            isNewFundSecret = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = {},
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.School,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Pengaturan Akun Dasar",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(imageVector = Icons.Default.Close, contentDescription = "Tutup")
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                TabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp))
                ) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(imageVector = Icons.Default.Person, contentDescription = "Akun", modifier = Modifier.size(20.dp)) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(imageVector = Icons.Default.School, contentDescription = "Profil Sekolah", modifier = Modifier.size(20.dp)) }
                    )
                    Tab(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(imageVector = Icons.Default.AccountBalanceWallet, contentDescription = "Pos Dana", modifier = Modifier.size(20.dp)) }
                    )
                    Tab(
                        selected = selectedTab == 3,
                        onClick = { selectedTab = 3 },
                        icon = { Icon(imageVector = Icons.Default.Info, contentDescription = "Info Aplikasi", modifier = Modifier.size(20.dp)) }
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                when (selectedTab) {
                    // TAB 0: LOGIN & AKUN
                    0 -> {
                        val activeRole = userSession.role
                        val activeName = if (activeRole == UserRole.BENDAHARA) schoolProfile.bendaharaName else schoolProfile.kepalaSekolahName

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (activeRole == UserRole.BENDAHARA) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (activeRole == UserRole.BENDAHARA) Icons.Default.Person else Icons.Default.AdminPanelSettings,
                                    contentDescription = null,
                                    tint = if (activeRole == UserRole.BENDAHARA) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(26.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "Akun Aktif: ${activeRole.label}",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        color = if (activeRole == UserRole.BENDAHARA) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onTertiaryContainer
                                    )
                                    Text(
                                        text = activeName,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Ganti Akun / Login Peran Section (Bendahara <-> Kepala Sekolah)
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            )
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.SwapHoriz,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Ganti Akun / Login Peran:", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                                Spacer(modifier = Modifier.height(8.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf(UserRole.BENDAHARA, UserRole.KEPALA_SEKOLAH).forEach { roleOption ->
                                        val isSel = selectedRoleToLogin == roleOption
                                        val isKepsek = roleOption == UserRole.KEPALA_SEKOLAH
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = when {
                                                isSel && isKepsek -> MaterialTheme.colorScheme.tertiary
                                                isSel -> MaterialTheme.colorScheme.primary
                                                else -> MaterialTheme.colorScheme.surface
                                            },
                                            border = BorderStroke(
                                                1.dp,
                                                if (isSel) Color.Transparent else MaterialTheme.colorScheme.outlineVariant
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag(if (isKepsek) "dialog_select_kepsek" else "dialog_select_bendahara")
                                                .clickable {
                                                    selectedRoleToLogin = roleOption
                                                    pinInput = ""
                                                }
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Center,
                                                modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp)
                                            ) {
                                                Icon(
                                                    imageVector = if (isKepsek) Icons.Default.AdminPanelSettings else Icons.Default.Person,
                                                    contentDescription = null,
                                                    tint = if (isSel) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = if (isKepsek) "Kepala Sekolah" else "Bendahara",
                                                    fontSize = 11.sp,
                                                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isSel) Color.White else MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                OutlinedTextField(
                                    value = loginNameInput,
                                    onValueChange = { loginNameInput = it },
                                    label = { Text("Nama Petugas", fontSize = 11.sp) },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    singleLine = true
                                )

                                Spacer(modifier = Modifier.height(8.dp))

                                OutlinedTextField(
                                    value = pinInput,
                                    onValueChange = { if (it.length <= 6) pinInput = it.filter { ch -> ch.isDigit() } },
                                    label = { Text("PIN Keamanan (Default: 123456)", fontSize = 11.sp) },
                                    placeholder = { Text("Masukkan 6 digit PIN") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("dialog_login_pin_input"),
                                    shape = RoundedCornerShape(10.dp),
                                    singleLine = true
                                )

                                Spacer(modifier = Modifier.height(10.dp))

                                Button(
                                    onClick = {
                                        val ok = onLoginAccount(selectedRoleToLogin, loginNameInput.ifBlank { selectedRoleToLogin.label }, pinInput)
                                        if (ok) {
                                            pinInput = ""
                                        }
                                    },
                                    enabled = pinInput.isNotBlank(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("dialog_login_submit_button"),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (selectedRoleToLogin == UserRole.KEPALA_SEKOLAH) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                                    )
                                ) {
                                    Text(
                                        text = "Login sebagai ${if (selectedRoleToLogin == UserRole.KEPALA_SEKOLAH) "Kepala Sekolah" else "Bendahara"}",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Mode Kunci Perangkat (Dual Role vs Khusus)
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            )
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text("Mode Perangkat Saat Layar Terkunci:", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    val modes = listOf(
                                        "ALL" to "Dual Role",
                                        "BENDAHARA" to "Bendahara",
                                        "KEPALA_SEKOLAH" to "Kepsek"
                                    )
                                    modes.forEach { (modeKey, label) ->
                                        val isModeSelected = deviceRoleLock == modeKey
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (isModeSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                                            border = BorderStroke(1.dp, if (isModeSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable { onSetDeviceRoleLock(modeKey) }
                                        ) {
                                            Text(
                                                text = label,
                                                fontSize = 10.sp,
                                                fontWeight = if (isModeSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isModeSelected) Color.White else MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Change PIN Section
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            )
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text("Ganti PIN Keamanan (${activeRole.label}):", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                Spacer(modifier = Modifier.height(8.dp))
                                OutlinedTextField(
                                    value = newPinInput,
                                    onValueChange = { if (it.length <= 6) newPinInput = it },
                                    label = { Text("PIN Baru (6 Angka)") },
                                    placeholder = { Text("Masukkan 6 digit angka") },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Button(
                                    onClick = {
                                        if (newPinInput.length == 6) {
                                            onUpdatePin(activeRole, newPinInput)
                                            newPinInput = ""
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    enabled = newPinInput.length == 6
                                ) {
                                    Text("Simpan PIN Baru", fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Backup & Restore Section
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            )
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AccountBalanceWallet,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Pencadangan Database Room (JSON)", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Ekspor seluruh catatan kas dan profil sekolah ke file JSON lokal untuk disimpan di Download HP atau dibagikan.",
                                    fontSize = 11.sp,
                                    color = Color.DarkGray
                                )
                                Spacer(modifier = Modifier.height(10.dp))

                                // Tombol Utama: Ekspor & Bagikan Langsung
                                Button(
                                    onClick = onExportJsonFile,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669))
                                ) {
                                    Icon(imageVector = Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Ekspor & Bagikan File JSON (Download)", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = { backupLauncher.launch("bku_backup_${System.currentTimeMillis()}.json") },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(10.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                                    ) {
                                        Icon(imageVector = Icons.Default.ArrowDownward, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Pilih Folder", fontSize = 11.sp)
                                    }
                                    Button(
                                        onClick = { restoreLauncher.launch(arrayOf("application/json", "*/*")) },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(10.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                                    ) {
                                        Icon(imageVector = Icons.Default.ArrowUpward, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Pulihkan", fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }

                    // TAB 1: PROFIL SEKOLAH (MULTI-SEKOLAH)
                    1 -> {
                        Text(
                            text = "Identitas Profil Sekolah (Dapat Digunakan Oleh Sekolah Mana Saja):",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        OutlinedTextField(
                            value = editSchoolName,
                            onValueChange = { editSchoolName = it },
                            label = { Text("Nama Sekolah") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedTextField(
                            value = editNpsn,
                            onValueChange = { editNpsn = it },
                            label = { Text("NPSN Sekolah") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedTextField(
                            value = editAddress,
                            onValueChange = { editAddress = it },
                            label = { Text("Alamat / Lokasi Sekolah") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        Text("Pejabat & Penandatangan BKU:", fontSize = 11.sp, fontWeight = FontWeight.Bold)

                        Spacer(modifier = Modifier.height(6.dp))

                        OutlinedTextField(
                            value = editKepsekName,
                            onValueChange = { editKepsekName = it },
                            label = { Text("Nama Kepala Sekolah") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        OutlinedTextField(
                            value = editKepsekNip,
                            onValueChange = { editKepsekNip = it },
                            label = { Text("NIP Kepala Sekolah") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedTextField(
                            value = editBendaharaName,
                            onValueChange = { editBendaharaName = it },
                            label = { Text("Nama Bendahara Sekolah") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        OutlinedTextField(
                            value = editBendaharaNip,
                            onValueChange = { editBendaharaNip = it },
                            label = { Text("NIP Bendahara Sekolah") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        Button(
                            onClick = {
                                val updated = SchoolProfile(
                                    schoolName = editSchoolName,
                                    npsn = editNpsn,
                                    address = editAddress,
                                    kepalaSekolahName = editKepsekName,
                                    kepalaSekolahNip = editKepsekNip,
                                    bendaharaName = editBendaharaName,
                                    bendaharaNip = editBendaharaNip
                                )
                                onUpdateProfile(updated)
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(imageVector = Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Simpan Identitas Sekolah", fontWeight = FontWeight.Bold)
                        }
                    }

                    // TAB 2: POS SUMBER DANA (EDITABLE & SECRET POS SUPPORT)
                    2 -> {
                        Text(
                            text = "Atur & Kelola Pos Sumber Dana:",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        if (userSession.role == UserRole.KEPALA_SEKOLAH) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFFFEF2F2),
                                border = BorderStroke(1.dp, Color(0xFFFCA5A5)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Lock,
                                        contentDescription = null,
                                        tint = Color(0xFFDC2626),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Mode Kepala Sekolah Aktif: Anda dapat membuat atau menandai Pos Sumber Dana sebagai Rahasia (🔒). Pos rahasia hanya terlihat oleh Kepala Sekolah dan tidak disinkronkan ke Google Sheets.",
                                        fontSize = 10.sp,
                                        color = Color(0xFF991B1B),
                                        lineHeight = 14.sp
                                    )
                                }
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Kelola nama pos sumber dana bersama sekolah. Untuk membuat atau melihat Pos Rahasia, silakan login sebagai Kepala Sekolah di tab Akun.",
                                    fontSize = 10.sp,
                                    color = Color.DarkGray,
                                    lineHeight = 14.sp,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // Filter list for display: If Bendahara, only display non-secret funds
                        val displayList = if (userSession.role == UserRole.KEPALA_SEKOLAH) {
                            fundSourceListState
                        } else {
                            fundSourceListState.filter { !it.isSecret }
                        }

                        displayList.forEachIndexed { index, oldSourceModel ->
                            androidx.compose.runtime.key(oldSourceModel.name) {
                                var currentItemName by remember(oldSourceModel.name) { mutableStateOf(oldSourceModel.name) }
                                var isSecretItem by remember(oldSourceModel.isSecret) { mutableStateOf(oldSourceModel.isSecret) }

                                Card(
                                    shape = RoundedCornerShape(10.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (oldSourceModel.isSecret) Color(0xFFFEF2F2) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                    ),
                                    border = if (oldSourceModel.isSecret) BorderStroke(1.dp, Color(0xFFFCA5A5)) else null,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                ) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            OutlinedTextField(
                                                value = currentItemName,
                                                onValueChange = { currentItemName = it },
                                                label = {
                                                    Text(
                                                        if (oldSourceModel.isSecret) "Pos Rahasia ${index + 1} 🔒" else "Pos ${index + 1}",
                                                        fontSize = 10.sp
                                                    )
                                                },
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(10.dp),
                                                singleLine = true
                                            )

                                            IconButton(
                                                onClick = {
                                                    if (currentItemName.isNotBlank()) {
                                                        val trimmed = currentItemName.trim()
                                                        if (trimmed != oldSourceModel.name) {
                                                            onRenameFundSource(oldSourceModel.name, trimmed)
                                                        }
                                                        val updatedList = fundSourceListState.map {
                                                            if (it.name == oldSourceModel.name) it.copy(name = trimmed, isSecret = isSecretItem) else it
                                                        }
                                                        fundSourceListState = updatedList
                                                        onUpdateFundSources(updatedList)
                                                        Toast.makeText(context, "Pos dana berhasil diperbarui", Toast.LENGTH_SHORT).show()
                                                    }
                                                },
                                                enabled = currentItemName.isNotBlank() && (currentItemName != oldSourceModel.name || isSecretItem != oldSourceModel.isSecret)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = "Simpan",
                                                    tint = if (currentItemName.isNotBlank() && (currentItemName != oldSourceModel.name || isSecretItem != oldSourceModel.isSecret)) MaterialTheme.colorScheme.primary else Color.LightGray
                                                )
                                            }

                                            val canDelete = if (userSession.role == UserRole.KEPALA_SEKOLAH) {
                                                fundSourceListState.size > 1
                                            } else {
                                                displayList.size > 1
                                            }
                                            if (canDelete) {
                                                IconButton(
                                                    onClick = {
                                                        val newList = fundSourceListState.filter { it.name != oldSourceModel.name }
                                                        fundSourceListState = newList
                                                        onUpdateFundSources(newList)
                                                    }
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Close,
                                                        contentDescription = "Hapus Pos",
                                                        tint = MaterialTheme.colorScheme.error
                                                    )
                                                }
                                            }
                                        }

                                        // Secret Toggle (Hanya untuk Kepala Sekolah)
                                        if (userSession.role == UserRole.KEPALA_SEKOLAH) {
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(
                                                        imageVector = if (isSecretItem) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                        contentDescription = null,
                                                        tint = if (isSecretItem) Color(0xFFDC2626) else Color.Gray,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text(
                                                        text = if (isSecretItem) "Pos Rahasia (Hanya Kepsek)" else "Pos Bersama (Kepsek & Bendahara)",
                                                        fontSize = 11.sp,
                                                        fontWeight = if (isSecretItem) FontWeight.Bold else FontWeight.Medium,
                                                        color = if (isSecretItem) Color(0xFFDC2626) else Color.DarkGray
                                                    )
                                                }
                                                Switch(
                                                    checked = isSecretItem,
                                                    onCheckedChange = { newSecret ->
                                                        isSecretItem = newSecret
                                                        val updatedList = fundSourceListState.map {
                                                            if (it.name == oldSourceModel.name) it.copy(isSecret = newSecret) else it
                                                        }
                                                        fundSourceListState = updatedList
                                                        onUpdateFundSources(updatedList)
                                                    },
                                                    modifier = Modifier
                                                        .height(24.dp)
                                                        .testTag("switch_secret_${oldSourceModel.name}")
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Text("Tambah Pos Dana Baru:", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(4.dp))

                        Card(
                            shape = RoundedCornerShape(10.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isNewFundSecret) Color(0xFFFEF2F2) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                            ),
                            border = if (isNewFundSecret) BorderStroke(1.dp, Color(0xFFFCA5A5)) else null,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    OutlinedTextField(
                                        value = newFundSourceInput,
                                        onValueChange = { newFundSourceInput = it },
                                        placeholder = { Text(if (isNewFundSecret) "Nama Pos Rahasia (cth: Dana Taktis)" else "Nama Pos Baru (cth: Koperasi Guru)", fontSize = 11.sp) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("new_fund_name_input"),
                                        shape = RoundedCornerShape(10.dp),
                                        singleLine = true
                                    )
                                    Button(
                                        onClick = {
                                            if (newFundSourceInput.isNotBlank()) {
                                                val cleanName = newFundSourceInput.trim()
                                                if (fundSourceListState.none { it.name.equals(cleanName, ignoreCase = true) }) {
                                                    val secretFlag = if (userSession.role == UserRole.KEPALA_SEKOLAH) isNewFundSecret else false
                                                    val newList = fundSourceListState + FundSourceModel(name = cleanName, isSecret = secretFlag)
                                                    fundSourceListState = newList
                                                    onUpdateFundSources(newList)
                                                    newFundSourceInput = ""
                                                    isNewFundSecret = false
                                                    Toast.makeText(
                                                        context,
                                                        if (secretFlag) "Pos Rahasia '$cleanName' berhasil dibuat 🔒" else "Pos dana berhasil ditambahkan",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                } else {
                                                    Toast.makeText(context, "Nama pos sudah ada", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        enabled = newFundSourceInput.isNotBlank(),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (isNewFundSecret) Color(0xFFDC2626) else MaterialTheme.colorScheme.primary
                                        ),
                                        modifier = Modifier.testTag("add_new_fund_button")
                                    ) {
                                        Text("Tambah", fontSize = 11.sp)
                                    }
                                }

                                if (userSession.role == UserRole.KEPALA_SEKOLAH) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { isNewFundSecret = !isNewFundSecret }
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                imageVector = if (isNewFundSecret) Icons.Default.Lock else Icons.Default.Visibility,
                                                contentDescription = null,
                                                tint = if (isNewFundSecret) Color(0xFFDC2626) else Color.Gray,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Column {
                                                Text(
                                                    text = if (isNewFundSecret) "Tandai sebagai Pos Rahasia 🔒" else "Pos Bersama (Kepsek & Bendahara)",
                                                    fontSize = 11.sp,
                                                    fontWeight = if (isNewFundSecret) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isNewFundSecret) Color(0xFFDC2626) else Color.DarkGray
                                                )
                                                if (isNewFundSecret) {
                                                    Text(
                                                        text = "Hanya bisa dilihat oleh Kepala Sekolah",
                                                        fontSize = 9.sp,
                                                        color = Color(0xFFB91C1C)
                                                    )
                                                }
                                            }
                                        }
                                        Switch(
                                            checked = isNewFundSecret,
                                            onCheckedChange = { isNewFundSecret = it },
                                            modifier = Modifier
                                                .height(24.dp)
                                                .testTag("new_fund_secret_switch")
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Button(
                            onClick = {
                                onUpdateFundSources(fundSourceListState)
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Selesai & Simpan Pos Dana", fontWeight = FontWeight.Bold)
                        }
                    }

                    // TAB 3: TENTANG & LISENSI APLIKASI
                    3 -> {
                        AboutScreen(
                            appName = "Kas Segitiga",
                            npsn = schoolProfile.npsn
                        )
                    }
                }
            }
        }
    )
}

