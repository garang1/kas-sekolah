package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.FundSourceDefaults
import com.example.data.model.TransactionEntity
import com.example.data.model.effectiveUnitName
import com.example.data.model.effectiveUnitPrice
import com.example.data.model.effectiveVolume
import com.example.data.repository.SyncState
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportScreen(
    transactions: List<TransactionEntity>,
    schoolProfile: com.example.data.model.SchoolProfile = com.example.data.model.SchoolProfile(),
    fundSources: List<String> = com.example.data.model.FundSourceDefaults.SOURCES,
    secretFundNames: Set<String> = emptySet(),
    currentRole: com.example.data.model.UserRole = com.example.data.model.UserRole.BENDAHARA,
    bkuReportState: com.example.viewmodel.BkuReportState = com.example.viewmodel.BkuReportState(),
    onSelectFundSource: (String) -> Unit = {},
    syncState: SyncState = SyncState.Idle,
    googleSheetsUrl: String = "",
    spreadsheetDocUrl: String = "",
    onSaveGoogleSheetsUrl: (String, String) -> Unit = { _, _ -> },
    onExportCsv: (Context, String?) -> Unit = { _, _ -> },
    onExportJson: (Context) -> Unit = {},
    onSyncAllToGoogleSheets: () -> Unit = {},
    onFetchFromGoogleSheets: () -> Unit = {},
    onDeleteAllData: () -> Unit = {},
    onSyncRkasToSheets: (List<com.example.data.model.RkasItem>) -> Unit = {},
    onFetchRkasFromSheets: (((List<com.example.data.model.RkasItem>) -> Unit)) -> Unit = {}
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    var subTab by remember { mutableStateOf(0) }

    val selectedFundSource = if (fundSources.contains(bkuReportState.selectedFundSource)) {
        bkuReportState.selectedFundSource
    } else {
        fundSources.firstOrNull() ?: "BOS Reguler"
    }
    LaunchedEffect(selectedFundSource, bkuReportState.selectedFundSource) {
        if (selectedFundSource != bkuReportState.selectedFundSource) {
            onSelectFundSource(selectedFundSource)
        }
    }
    var showDeleteAllConfirmDialog by remember { mutableStateOf(false) }

    val currencyFormatter = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
        maximumFractionDigits = 0
        minimumFractionDigits = 0
    }
    val dateFormatter = SimpleDateFormat("dd/MM/yyyy", Locale("id", "ID"))

    // Menggunakan data hasil kalkulasi background thread (Dispatchers.Default) dari ViewModel
    val listWithRunningBalance = bkuReportState.itemsWithBalance
    val totalIncome = bkuReportState.totalIncome
    val totalExpense = bkuReportState.totalExpense
    val netBalance = bkuReportState.netBalance

    var activePrintWebView by remember { mutableStateOf<WebView?>(null) }

    fun generateAndPrintPdf() {
        try {
            val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
            if (printManager == null) {
                Toast.makeText(context, "Layanan cetak dokumen tidak tersedia di perangkat ini", Toast.LENGTH_SHORT).show()
                return
            }

            val fullHtml = buildBkuPrintHtml(
                selectedFundSource = selectedFundSource,
                schoolProfile = schoolProfile,
                listWithRunningBalance = listWithRunningBalance,
                totalIncome = totalIncome,
                totalExpense = totalExpense,
                netBalance = netBalance
            )

            val webView = WebView(context).apply {
                settings.defaultTextEncodingName = "utf-8"
            }
            activePrintWebView = webView
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    val printAdapter = webView.createPrintDocumentAdapter("BKU_${selectedFundSource.replace(" ", "_")}")
                    val jobName = "Laporan BKU - $selectedFundSource"
                    val printAttributes = PrintAttributes.Builder()
                        .setMediaSize(PrintAttributes.MediaSize.ISO_A4.asLandscape())
                        .build()
                    printManager.print(jobName, printAdapter, printAttributes)
                    activePrintWebView = null
                }
            }

            webView.loadDataWithBaseURL(null, fullHtml, "text/html", "UTF-8", null)
        } catch (e: Exception) {
            Toast.makeText(context, "Gagal mencetak PDF: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        // Sub-Tab Switcher (BKU Kas vs RKAS)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (subTab == 0) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable { subTab = 0 }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Laporan Kas",
                    fontSize = 12.sp,
                    fontWeight = if (subTab == 0) FontWeight.Bold else FontWeight.Medium,
                    color = if (subTab == 0) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (subTab == 1) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable { subTab = 1 }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Kertas Kerja",
                    fontSize = 12.sp,
                    fontWeight = if (subTab == 1) FontWeight.Bold else FontWeight.Medium,
                    color = if (subTab == 1) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (subTab == 1) {
            RkasScreen(
                fundSources = fundSources,
                secretFundNames = secretFundNames,
                schoolProfile = schoolProfile,
                googleSheetsUrl = googleSheetsUrl,
                spreadsheetDocUrl = spreadsheetDocUrl,
                onSyncRkasToSheets = onSyncRkasToSheets,
                onFetchRkasFromSheets = onFetchRkasFromSheets,
                onSaveGoogleSheetsUrl = onSaveGoogleSheetsUrl
            )
        } else {
        // Action Buttons: Ekspor CSV, Backup JSON, Cetak PDF, & Reset Kas
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { onExportCsv(context, selectedFundSource) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = "Ekspor CSV",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Ekspor CSV", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = { onExportJson(context) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = "Backup JSON",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Backup JSON", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { generateAndPrintPdf() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C3AED)),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.PictureAsPdf,
                        contentDescription = "Cetak PDF",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Cetak PDF", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = { showDeleteAllConfirmDialog = true },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.weight(0.7f)
                ) {
                    Text("Reset Kas", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Filters Bar (Sumber Dana - Sama seperti di Kertas Kerja)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.AccountBalanceWallet,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "PILIH SUMBER DANA",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Text(
                        text = if (selectedFundSource in secretFundNames) "🔒 $selectedFundSource" else selectedFundSource,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (selectedFundSource in secretFundNames) Color(0xFFDC2626) else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Chips Pilihan Sumber Dana
                val allSources = if (fundSources.isNotEmpty()) fundSources else FundSourceDefaults.SOURCES
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(allSources) { fund ->
                        val isSelected = selectedFundSource.equals(fund, ignoreCase = true)
                        val isSecretFund = fund in secretFundNames
                        FilterChip(
                            selected = isSelected,
                            onClick = { onSelectFundSource(fund) },
                            label = {
                                Text(
                                    text = if (isSecretFund) "🔒 $fund" else fund,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected || isSecretFund) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            leadingIcon = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else null,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = if (isSecretFund) Color(0xFFDC2626) else MaterialTheme.colorScheme.primary,
                                selectedLabelColor = Color.White,
                                selectedLeadingIconColor = Color.White,
                                containerColor = if (isSecretFund) Color(0xFFFEE2E2) else Color(0xFFF1F5F9),
                                labelColor = if (isSecretFund) Color(0xFF991B1B) else Color(0xFF334155)
                            ),
                            shape = RoundedCornerShape(12.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Summary Card
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("Total Pemasukan", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                        Text(currencyFormatter.format(totalIncome), style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold, color = Color(0xFF059669)))
                    }
                    Column {
                        Text("Total Pengeluaran", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                        Text(currencyFormatter.format(totalExpense), style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold, color = Color(0xFFDC2626)))
                    }
                    Column {
                        Text("Saldo Kas BKU", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                        Text(
                            currencyFormatter.format(netBalance),
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.ExtraBold,
                                color = if (netBalance >= 0) Color(0xFF1D4ED8) else Color(0xFFDC2626)
                            )
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Printable BKU Table View
        Text(
            text = "Tabel Buku Kas Umum (BKU)",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
        )

        Spacer(modifier = Modifier.height(6.dp))

        val scrollState = rememberScrollState()

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color.White, RoundedCornerShape(12.dp))
                .horizontalScroll(scrollState)
        ) {
            Column(modifier = Modifier.width(1140.dp)) {
                // Table Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(vertical = 10.dp, horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("No", modifier = Modifier.width(36.dp), style = MaterialTheme.typography.labelMedium.copy(color = Color.White, fontWeight = FontWeight.Bold))
                    Text("Tanggal", modifier = Modifier.width(90.dp), style = MaterialTheme.typography.labelMedium.copy(color = Color.White, fontWeight = FontWeight.Bold))
                    Text("Uraian Transaksi", modifier = Modifier.width(230.dp), style = MaterialTheme.typography.labelMedium.copy(color = Color.White, fontWeight = FontWeight.Bold))
                    Text("Volume", modifier = Modifier.width(65.dp), style = MaterialTheme.typography.labelMedium.copy(color = Color.White, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center))
                    Text("Satuan", modifier = Modifier.width(70.dp), style = MaterialTheme.typography.labelMedium.copy(color = Color.White, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center))
                    Text("Harga Satuan", modifier = Modifier.width(115.dp).padding(end = 6.dp), style = MaterialTheme.typography.labelMedium.copy(color = Color.White, fontWeight = FontWeight.Bold))
                    Text("Pemasukan", modifier = Modifier.width(120.dp), style = MaterialTheme.typography.labelMedium.copy(color = Color.White, fontWeight = FontWeight.Bold))
                    Text("Pengeluaran", modifier = Modifier.width(120.dp), style = MaterialTheme.typography.labelMedium.copy(color = Color.White, fontWeight = FontWeight.Bold))
                    Text("Saldo", modifier = Modifier.width(120.dp), style = MaterialTheme.typography.labelMedium.copy(color = Color.White, fontWeight = FontWeight.Bold))
                    Text("Pencatat", modifier = Modifier.width(84.dp), style = MaterialTheme.typography.labelMedium.copy(color = Color.White, fontWeight = FontWeight.Bold))
                }

                if (listWithRunningBalance.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Tidak ada data transaksi BKU", color = Color.Gray)
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth()) {
                        itemsIndexed(listWithRunningBalance) { index, (item, runningBalance) ->
                            val effVol = item.effectiveVolume()
                            val volumeDisplay = if (effVol % 1.0 == 0.0) effVol.toInt().toString() else effVol.toString()
                            val unitDisplay = item.effectiveUnitName()
                            val unitPriceDisplay = currencyFormatter.format(item.effectiveUnitPrice())

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (index % 2 == 0) Color(0xFFF8FAFC) else Color.White)
                                    .padding(vertical = 10.dp, horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("${index + 1}", modifier = Modifier.width(36.dp), style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFF1E293B)))
                                Text(dateFormatter.format(Date(item.date)), modifier = Modifier.width(90.dp), style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFF334155)))
                                Text(item.title, modifier = Modifier.width(230.dp), style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold, color = Color(0xFF0F172A)))
                                Text(volumeDisplay, modifier = Modifier.width(65.dp), style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFF334155), textAlign = TextAlign.Center))
                                Text(unitDisplay, modifier = Modifier.width(70.dp), style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFF334155), textAlign = TextAlign.Center))
                                Text(
                                    text = unitPriceDisplay,
                                    modifier = Modifier.width(115.dp).padding(end = 6.dp),
                                    style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFF334155), fontWeight = FontWeight.Medium)
                                )
                                Text(
                                    if (item.type == "PEMASUKAN") currencyFormatter.format(item.amount) else "-",
                                    modifier = Modifier.width(120.dp),
                                    style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFF047857), fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    if (item.type == "PENGELUARAN") currencyFormatter.format(item.amount) else "-",
                                    modifier = Modifier.width(120.dp),
                                    style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFFB91C1C), fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    currencyFormatter.format(runningBalance),
                                    modifier = Modifier.width(120.dp),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = if (runningBalance >= 0) Color(0xFF1E3A8A) else Color(0xFFB91C1C)
                                    )
                                )
                                Text(
                                    text = if (item.recordedByRole.contains("Kepala", ignoreCase = true)) "Kepsek" else "Bendahara",
                                    modifier = Modifier.width(84.dp),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = if (item.recordedByRole.contains("Kepala", ignoreCase = true)) Color(0xFF92400E) else Color(0xFF1E40AF)
                                    )
                                )
                            }
                            HorizontalDivider(color = Color(0xFFE2E8F0))
                        }
                    }
                }
            }
        }
    }
    }

    if (showDeleteAllConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteAllConfirmDialog = false },
            title = { Text("Konfirmasi Reset Semua Data", fontWeight = FontWeight.Bold) },
            text = { Text("Apakah Anda yakin ingin mereset SEMUA data transaksi? Semua saldo kas akan kembali ke Rp 0.") },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteAllConfirmDialog = false
                        onDeleteAllData()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                ) {
                    Text("Ya, Reset Semua Data")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAllConfirmDialog = false }) {
                    Text("Batal")
                }
            }
        )
    }
}

private fun escapeHtml(text: String): String {
    return text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")
}

internal fun buildBkuPrintHtml(
    selectedFundSource: String,
    schoolProfile: com.example.data.model.SchoolProfile,
    listWithRunningBalance: List<com.example.viewmodel.TransactionWithBalance>,
    totalIncome: Double,
    totalExpense: Double,
    netBalance: Double
): String {
    val currencyFormatter = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
        maximumFractionDigits = 0
        minimumFractionDigits = 0
    }
    val dateFormatter = SimpleDateFormat("dd/MM/yyyy", Locale("id", "ID"))

    val htmlRows = StringBuilder()
    if (listWithRunningBalance.isEmpty()) {
        htmlRows.append(
            """
            <tr>
                <td colspan="10" style="text-align:center; padding:14px; border:1px solid #cbd5e1; color:#64748b;">
                    Belum ada transaksi pada sumber dana ini.
                </td>
            </tr>
            """.trimIndent()
        )
    } else {
        listWithRunningBalance.forEachIndexed { index, (item, runningBalance) ->
            val effVol = item.effectiveVolume()
            val volumeStr = if (effVol % 1.0 == 0.0) effVol.toInt().toString() else effVol.toString()
            val unitStr = escapeHtml(item.effectiveUnitName())
            val unitPriceStr = escapeHtml(currencyFormatter.format(item.effectiveUnitPrice()))
            val dateStr = dateFormatter.format(Date(item.date))
            val inStr = if (item.type == "PEMASUKAN") escapeHtml(currencyFormatter.format(item.amount)) else "-"
            val outStr = if (item.type == "PENGELUARAN") escapeHtml(currencyFormatter.format(item.amount)) else "-"
            val balStr = escapeHtml(currencyFormatter.format(runningBalance))
            val roleStr = if (item.recordedByRole.contains("Kepala", ignoreCase = true)) "Kepsek" else "Bendahara"

            htmlRows.append(
                """
                <tr>
                    <td style="text-align:center;">${index + 1}</td>
                    <td style="text-align:center; white-space:nowrap;">$dateStr</td>
                    <td>${escapeHtml(item.title)}</td>
                    <td style="text-align:center; white-space:nowrap;">$volumeStr</td>
                    <td style="text-align:center;">$unitStr</td>
                    <td style="text-align:right; white-space:nowrap;">$unitPriceStr</td>
                    <td style="text-align:right; white-space:nowrap; color:#059669;">$inStr</td>
                    <td style="text-align:right; white-space:nowrap; color:#dc2626;">$outStr</td>
                    <td style="text-align:right; white-space:nowrap; font-weight:bold;">$balStr</td>
                    <td style="text-align:center; white-space:nowrap;">$roleStr</td>
                </tr>
                """.trimIndent()
            )
        }
    }

    val safeFund = escapeHtml(selectedFundSource)
    val safeSchoolName = escapeHtml(schoolProfile.schoolName.uppercase())
    val safeNpsn = escapeHtml(schoolProfile.npsn)
    val safeAddress = escapeHtml(schoolProfile.address)
    val safeKepsek = escapeHtml(schoolProfile.kepalaSekolahName)
    val safeKepsekNip = escapeHtml(schoolProfile.kepalaSekolahNip)
    val safeBendahara = escapeHtml(schoolProfile.bendaharaName)
    val safeBendaharaNip = escapeHtml(schoolProfile.bendaharaNip)

    return """
        <!DOCTYPE html>
        <html>
        <head>
            <meta charset="utf-8">
            <title>Buku Kas Umum - $safeFund</title>
            <style>
                @page { size: A4 landscape; margin: 12mm; }
                body { font-family: sans-serif; font-size: 11px; margin: 16px; color: #1e293b; }
                h2, h3, p { margin: 2px 0; text-align: center; }
                table.bku-table { width: 100%; border-collapse: collapse; margin-top: 14px; font-size: 10px; }
                table.bku-table th { background-color: #1e40af; color: white; padding: 7px 6px; border: 1px solid #1e3a8a; white-space: nowrap; }
                table.bku-table td { padding: 6px; border: 1px solid #cbd5e1; vertical-align: middle; }
                table.bku-table tbody tr:nth-child(even) { background-color: #f8fafc; }
                .summary-box { margin-top: 14px; padding: 8px 10px; background: #f1f5f9; border-radius: 6px; border: 1px solid #cbd5e1; }
                .signature-table { width: 100%; margin-top: 32px; border: none; }
                .signature-table td { border: none; text-align: center; width: 50%; }
            </style>
        </head>
        <body>
            <h2>$safeSchoolName</h2>
            <p>NPSN: $safeNpsn • $safeAddress</p>
            <hr style="border: 1px solid #333; margin: 8px 0 14px 0;">
            <h3>LAPORAN BUKU KAS UMUM (BKU)</h3>
            <p>Sumber Dana: <strong>$safeFund</strong></p>

            <table class="bku-table">
                <thead>
                    <tr>
                        <th style="width:4%;">No</th>
                        <th style="width:9%;">Tanggal</th>
                        <th style="width:23%;">Uraian Transaksi</th>
                        <th style="width:6%;">Volume</th>
                        <th style="width:7%;">Satuan</th>
                        <th style="width:11%;">Harga Satuan</th>
                        <th style="width:11%;">Pemasukan</th>
                        <th style="width:11%;">Pengeluaran</th>
                        <th style="width:11%;">Saldo</th>
                        <th style="width:7%;">Pencatat</th>
                    </tr>
                </thead>
                <tbody>
                    $htmlRows
                </tbody>
            </table>

            <div class="summary-box">
                <p style="text-align:left; margin:3px 0;"><strong>Total Pemasukan:</strong> ${escapeHtml(currencyFormatter.format(totalIncome))}</p>
                <p style="text-align:left; margin:3px 0;"><strong>Total Pengeluaran:</strong> ${escapeHtml(currencyFormatter.format(totalExpense))}</p>
                <p style="text-align:left; margin:3px 0;"><strong>Saldo Akhir:</strong> ${escapeHtml(currencyFormatter.format(netBalance))}</p>
            </div>

            <table class="signature-table">
                <tr>
                    <td>
                        Mengetahui,<br>
                        <strong>Kepala Sekolah</strong><br><br><br><br>
                        <u><strong>$safeKepsek</strong></u><br>
                        NIP. $safeKepsekNip
                    </td>
                    <td>
                        Dibuat oleh,<br>
                        <strong>Bendahara Sekolah</strong><br><br><br><br>
                        <u><strong>$safeBendahara</strong></u><br>
                        NIP. $safeBendaharaNip
                    </td>
                </tr>
            </table>
        </body>
        </html>
    """.trimIndent()
}

