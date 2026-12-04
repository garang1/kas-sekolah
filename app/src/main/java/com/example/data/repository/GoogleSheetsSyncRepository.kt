package com.example.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import com.example.data.dao.TransactionDao
import com.example.data.model.TransactionEntity
import com.example.data.model.effectiveUnitName
import com.example.data.model.effectiveUnitPrice
import com.example.data.model.effectiveVolume
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

data class SyncFetchResult(
    val transactions: List<TransactionEntity>,
    val fundSources: List<String>
)

class GoogleSheetsSyncRepository(
    private val transactionDao: TransactionDao
) : BkuSyncRepository {

    private val _syncState = MutableStateFlow<SyncState>(SyncState.Idle)
    override val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    companion object {
        private const val TAG = "GoogleSheetsSync"

        private fun escapeCsvField(value: String): String {
            return "\"${value.replace("\"", "\"\"")}\""
        }

        fun buildCsvContent(transactions: List<TransactionEntity>): String {
            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            val csvBuilder = StringBuilder()
            csvBuilder.append("No,ID,Tanggal,Sumber Dana,Tipe,Uraian Transaksi,Volume,Satuan,Harga Satuan (Rp),Penerimaan (Rp),Pengeluaran (Rp),Saldo (Rp),Status Approval,Pencatat,Catatan\n")

            val orderedTransactions = transactions.sortedWith(compareBy({ it.date }, { it.id }))
            var runningBalance = 0L

            orderedTransactions.forEachIndexed { index, tx ->
                val dateStr = dateFormat.format(Date(tx.date))
                val income = if (tx.type == "PEMASUKAN") tx.amount.roundToLong() else 0L
                val expense = if (tx.type == "PENGELUARAN") tx.amount.roundToLong() else 0L
                if (tx.approvalStatus != "DITOLAK") {
                    runningBalance += (income - expense)
                }

                val cleanNotes = tx.notes.replace(Regex("^Vol:\\s*[^•]+•\\s*", RegexOption.IGNORE_CASE), "").trim()
                val vol = tx.effectiveVolume()
                val volDisplay = if (vol % 1.0 == 0.0) vol.toLong().toString() else vol.toString()
                val sat = tx.effectiveUnitName()
                val uPrice = tx.effectiveUnitPrice().roundToLong()

                csvBuilder.append(
                    "${index + 1},${tx.id},${escapeCsvField(dateStr)},${escapeCsvField(tx.fundSource)},${escapeCsvField(tx.type)},${escapeCsvField(tx.title)},$volDisplay,${escapeCsvField(sat)},$uPrice,$income,$expense,$runningBalance,${escapeCsvField(tx.approvalStatus)},${escapeCsvField(tx.recordedByRole)},${escapeCsvField(cleanNotes)}\n"
                )
            }

            return csvBuilder.toString()
        }

        val APPS_SCRIPT_TEMPLATE = """
function doPost(e) {
  try {
    var ss = SpreadsheetApp.getActiveSpreadsheet();
    var contents = JSON.parse(e.postData.contents);
    var action = contents.action || (contents.rkasItems ? 'sync_rkas' : 'sync_all');

    purgeMixedSheets(ss);

    if (contents.fundSources && Array.isArray(contents.fundSources) && contents.fundSources.length > 0) {
      saveCustomFundSources(ss, contents.fundSources);
    }

    if (action === 'sync_fund_sources') {
      return ContentService.createTextOutput(JSON.stringify({
        status: "SUCCESS",
        message: "Daftar Pos Sumber Dana berhasil diperbarui."
      })).setMimeType(ContentService.MimeType.JSON);
    }

    // 1. SINKRONISASI RKAS / PAGU
    if (action === 'sync_rkas' || contents.rkasItems) {
      var rkasItems = contents.rkasItems || [];
      var rkasBySource = {};
      
      rkasItems.forEach(function(item) {
        var src = (item.fundSource && item.fundSource.trim()) || 'BOS Reguler';
        if (!rkasBySource[src]) rkasBySource[src] = [];
        rkasBySource[src].push(item);
      });

      var headerTitles = ["No", "ID", "Uraian Belanja", "Volume", "Satuan", "Tarif Satuan (Rp)", "Jumlah Pagu (Rp)", "Sumber Dana"];

      for (var src in rkasBySource) {
        var cleanSheetName = 'RKAS_' + src.replace(/[\/\\\?\*\[\]]/g, '_').trim();
        var rSheet = ss.getSheetByName(cleanSheetName) || ss.insertSheet(cleanSheetName);
        rSheet.clear();
        
        rSheet.appendRow(headerTitles);
        rSheet.getRange(1, 1, 1, headerTitles.length).setFontWeight("bold").setBackground("#059669").setFontColor("#FFFFFF");

        var rows = [];
        var totalPagu = 0;

        rkasBySource[src].forEach(function(it, idx) {
          var tarif = parseNumberVal(it.tarifHarga);
          var jlh = parseNumberVal(it.jumlah);
          if (jlh === 0 && tarif > 0) {
            var volNum = parseNumberVal(it.volume) || 1;
            jlh = tarif * volNum;
          }
          totalPagu += jlh;

          var rawSatRkas = String(it.satuan || '').trim();
          if (tarif <= 0 && isRupiahOrNumeric(rawSatRkas)) {
            var exTarif = parseNumberVal(rawSatRkas);
            if (exTarif > 0) tarif = exTarif;
          }
          var satRkas = sanitizeUnitString(rawSatRkas, false);

          rows.push([
            idx + 1,
            it.id || (idx + 1),
            it.uraian || '',
            it.volume || '1',
            satRkas,
            tarif,
            jlh,
            src
          ]);
        });

        if (rows.length > 0) {
          rSheet.getRange(2, 1, rows.length, headerTitles.length).setValues(rows);
          // Kolom 5: Satuan (Teks murni @: buah, lusin, siswa, rim, dll)
          rSheet.getRange(2, 5, rows.length, 1).setNumberFormat("@");
          // Kolom 6 & 7: Tarif Satuan (Rp) & Jumlah Pagu (Rp) format Angka Rupiah
          rSheet.getRange(2, 6, rows.length, 2).setNumberFormat("#,##0");

          var totalRow = ["", "", "TOTAL PAGU ANGGARAN", "", "", "", totalPagu, src];
          rSheet.appendRow(totalRow);
          var lastRowIdx = rows.length + 2;
          rSheet.getRange(lastRowIdx, 1, 1, headerTitles.length).setFontWeight("bold").setBackground("#ECFDF5");
          rSheet.getRange(lastRowIdx, 7, 1, 1).setNumberFormat("#,##0");
        }
      }

      cleanupDefaultSheet(ss);
      return ContentService.createTextOutput(JSON.stringify({
        status: "SUCCESS",
        count: rkasItems.length,
        message: "Sinkronisasi RKAS berhasil."
      })).setMimeType(ContentService.MimeType.JSON);
    }

    // 2. SINKRONISASI BKU / TRANSAKSI
    var transactions = contents.transactions || [];

    var bkuHeaders = [
      "No",
      "No ID Transaksi",
      "Tanggal",
      "Sumber Dana",
      "Uraian Transaksi",
      "Volume",
      "Satuan",
      "Harga Satuan (Rp)",
      "Pemasukan (Rp)",
      "Pengeluaran (Rp)",
      "Saldo Kas (Rp)",
      "Status Verifikasi",
      "Pencatat",
      "Catatan"
    ];

    if (transactions.length === 0) {
      var allFundSourcesToClear = (contents.fundSources && contents.fundSources.length > 0) ? contents.fundSources : getAllFundSources(ss);
      allFundSourcesToClear.forEach(function(src) {
        var sheetName = 'BKU_' + src.replace(/[\/\\\?\*\[\]]/g, '_').trim();
        var bkuSheet = ss.getSheetByName(sheetName);
        if (bkuSheet) {
          bkuSheet.clear();
          bkuSheet.appendRow(bkuHeaders);
          bkuSheet.getRange(1, 1, 1, bkuHeaders.length).setFontWeight("bold").setBackground("#1E40AF").setFontColor("#FFFFFF");
        }
      });
      return ContentService.createTextOutput(JSON.stringify({
        status: "SUCCESS",
        count: 0,
        message: "Data transaksi telah dibersihkan."
      })).setMimeType(ContentService.MimeType.JSON);
    }

    var txBySource = {};

    transactions.forEach(function(tx) {
      var src = (tx.fundSource && tx.fundSource.trim()) || 'BOS Reguler';
      if (!txBySource[src]) txBySource[src] = [];
      txBySource[src].push(tx);
    });

    var bkuHeaders = [
      "No",
      "No ID Transaksi",
      "Tanggal",
      "Sumber Dana",
      "Uraian Transaksi",
      "Volume",
      "Satuan",
      "Harga Satuan (Rp)",
      "Pemasukan (Rp)",
      "Pengeluaran (Rp)",
      "Saldo Kas (Rp)",
      "Status Verifikasi",
      "Pencatat",
      "Catatan"
    ];

    var updatedSheetNames = [];

    for (var fundSource in txBySource) {
      var sheetName = 'BKU_' + fundSource.replace(/[\/\\\?\*\[\]]/g, '_').trim();
      var bkuSheet = ss.getSheetByName(sheetName) || ss.insertSheet(sheetName);
      bkuSheet.clear();

      bkuSheet.appendRow(bkuHeaders);
      bkuSheet.getRange(1, 1, 1, bkuHeaders.length).setFontWeight("bold").setBackground("#1E40AF").setFontColor("#FFFFFF");

      var listTx = txBySource[fundSource].slice().sort(function(a, b) {
        var dateA = typeof a.date === 'number' ? a.date : new Date(a.date).getTime();
        var dateB = typeof b.date === 'number' ? b.date : new Date(b.date).getTime();
        return (dateA || 0) - (dateB || 0);
      });

      var sRows = [];
      var runningBalance = 0;
      var totalIncome = 0;
      var totalExpense = 0;

      listTx.forEach(function(tx, idx) {
        var dateStr = formatDateVal(tx.date);
        var rawAmount = parseNumberVal(tx.amount);
        var isIncome = (tx.type === 'PEMASUKAN' || tx.type === 'INCOME');
        var inc = isIncome ? rawAmount : 0;
        var exp = !isIncome ? rawAmount : 0;

        totalIncome += inc;
        totalExpense += exp;
        runningBalance = runningBalance + inc - exp;

        var vol = parseNumberVal(tx.volume) || 1;
        var rawSat = String(tx.unitName || tx.satuan || '').trim();
        var uPrice = parseNumberVal(tx.unitPrice);

        // Jika kolom Satuan tidak sengaja terisi angka atau rupiah, pindahkan ke uPrice jika uPrice belum ada
        if (uPrice <= 0 && isRupiahOrNumeric(rawSat)) {
          var extractedPrice = parseNumberVal(rawSat);
          if (extractedPrice > 0) uPrice = extractedPrice;
        }

        // Satuan wajib berupa unit fisik (buah, lusin, siswa, rim, dll), BUKAN rupiah!
        var sat = sanitizeUnitString(rawSat, isIncome);
        if (uPrice <= 0) {
          uPrice = vol > 0 ? (rawAmount / vol) : rawAmount;
        }

        var roleText = 'Bendahara';
        if (tx.recordedByRole) {
          var rLower = String(tx.recordedByRole).toLowerCase();
          if (rLower.indexOf('kepala') !== -1 || rLower.indexOf('kepsek') !== -1) {
            roleText = 'Kepala Sekolah';
          } else {
            roleText = 'Bendahara';
          }
        }

        var cleanNotes = tx.notes ? String(tx.notes).replace(/^Vol:\s*[^•]+•\s*/i, '').trim() : '';

        sRows.push([
          idx + 1,
          tx.id || (idx + 1),
          dateStr,
          fundSource,
          tx.title || tx.description || '',
          vol,
          sat,
          uPrice,
          inc,
          exp,
          runningBalance,
          tx.approvalStatus || 'VERIFIED',
          roleText,
          cleanNotes
        ]);
      });

      if (sRows.length > 0) {
        bkuSheet.getRange(2, 1, sRows.length, bkuHeaders.length).setValues(sRows);
        // Kolom 6: Volume (angka / desimal)
        bkuSheet.getRange(2, 6, sRows.length, 1).setNumberFormat("#,##0.##");
        // Kolom 7: Satuan (Teks murni: buah, lusin, siswa, rim, dll - BUKAN rupiah)
        bkuSheet.getRange(2, 7, sRows.length, 1).setNumberFormat("@");
        // Kolom 8-11: Harga Satuan (Rp), Pemasukan (Rp), Pengeluaran (Rp), Saldo Kas (Rp) -> Format Angka Rupiah
        bkuSheet.getRange(2, 8, sRows.length, 4).setNumberFormat("#,##0");

        var totalRow = [
          "",
          "",
          "",
          fundSource,
          "TOTAL KESELURUHAN " + fundSource.toUpperCase(),
          "",
          "",
          "",
          totalIncome,
          totalExpense,
          runningBalance,
          "",
          "",
          ""
        ];
        bkuSheet.appendRow(totalRow);
        var lastRowIdx = sRows.length + 2;
        bkuSheet.getRange(lastRowIdx, 1, 1, bkuHeaders.length).setFontWeight("bold").setBackground("#EFF6FF");
        bkuSheet.getRange(lastRowIdx, 9, 1, 3).setNumberFormat("#,##0");
      }

      updatedSheetNames.push(sheetName);
    }

    if (Object.keys(txBySource).length === 0) {
      var defaultSheet = ss.getSheetByName('BKU_BOS Reguler') || ss.insertSheet('BKU_BOS Reguler');
      defaultSheet.clear();
      defaultSheet.appendRow(bkuHeaders);
      defaultSheet.getRange(1, 1, 1, bkuHeaders.length).setFontWeight("bold").setBackground("#1E40AF").setFontColor("#FFFFFF");
      updatedSheetNames.push('BKU_BOS Reguler');
    }

    cleanupDefaultSheet(ss);

    return ContentService.createTextOutput(JSON.stringify({
      status: "SUCCESS",
      count: transactions.length,
      message: "Berhasil sinkron " + transactions.length + " transaksi ke: " + updatedSheetNames.join(', ')
    })).setMimeType(ContentService.MimeType.JSON);

  } catch (err) {
    return ContentService.createTextOutput(JSON.stringify({ status: "ERROR", message: err.toString() }))
      .setMimeType(ContentService.MimeType.JSON);
  }
}

function saveCustomFundSources(ss, sources) {
  try {
    var sheet = ss.getSheetByName('_CONFIG_POS_DANA') || ss.insertSheet('_CONFIG_POS_DANA');
    sheet.clear();
    sheet.appendRow(["Pos Sumber Dana"]);
    
    var bkuHeaders = ["No", "No ID Transaksi", "Tanggal", "Sumber Dana", "Uraian Transaksi", "Volume", "Satuan", "Harga Satuan (Rp)", "Pemasukan (Rp)", "Pengeluaran (Rp)", "Saldo Kas (Rp)", "Status Verifikasi", "Pencatat", "Catatan"];
    var rkasHeaders = ["No", "ID", "Uraian Belanja", "Volume", "Satuan", "Tarif Satuan (Rp)", "Jumlah Pagu (Rp)", "Sumber Dana"];

    sources.forEach(function(s) {
      if (s && String(s).trim()) {
        var src = String(s).trim();
        sheet.appendRow([src]);
        
        var bkuName = 'BKU_' + src.replace(/[\/\\?\*\[\]]/g, '_').trim();
        if (!ss.getSheetByName(bkuName)) {
            var bkuSheet = ss.insertSheet(bkuName);
            bkuSheet.appendRow(bkuHeaders);
            bkuSheet.getRange(1, 1, 1, bkuHeaders.length).setFontWeight("bold").setBackground("#1E40AF").setFontColor("#FFFFFF");
        }
        
        var rkasName = 'RKAS_' + src.replace(/[\/\\?\*\[\]]/g, '_').trim();
        if (!ss.getSheetByName(rkasName)) {
            var rkasSheet = ss.insertSheet(rkasName);
            rkasSheet.appendRow(rkasHeaders);
            rkasSheet.getRange(1, 1, 1, rkasHeaders.length).setFontWeight("bold").setBackground("#059669").setFontColor("#FFFFFF");
        }
      }
    });
    sheet.hideSheet();
    if (typeof cleanupDefaultSheet === 'function') cleanupDefaultSheet(ss);
  } catch (e) {}
}

function getAllFundSources(ss) {
  var sources = [];
  var allSheets = ss.getSheets();
  var bkuSheetNames = {};
  var rkasSheetNames = {};
  
  allSheets.forEach(function(s) {
    var sName = s.getName().trim();
    if (sName.indexOf('BKU_') === 0 && sName !== 'BKU_Semua' && sName !== 'SEMUA BKU') {
      var n = sName.replace('BKU_', '').trim();
      if (n) {
        bkuSheetNames[n] = true;
        if (sources.indexOf(n) === -1) sources.push(n);
      }
    } else if (sName.indexOf('RKAS_') === 0 && sName !== 'RKAS_Semua') {
      var n2 = sName.replace('RKAS_', '').trim();
      if (n2) {
        rkasSheetNames[n2] = true;
      }
    }
  });

  // Jika ada tab RKAS yang belum ada tab BKU-nya, tambahkan
  for (var rkasSrc in rkasSheetNames) {
    if (sources.indexOf(rkasSrc) === -1) {
      sources.push(rkasSrc);
    }
  }

  // Jika belum ada tab BKU maupun RKAS (misal spreadsheet baru dibuat), periksa _CONFIG_POS_DANA
  if (sources.length === 0) {
    try {
      var cfgSheet = ss.getSheetByName('_CONFIG_POS_DANA');
      if (cfgSheet) {
        var cfgData = cfgSheet.getDataRange().getValues();
        for (var k = 1; k < cfgData.length; k++) {
          var v = String(cfgData[k][0] || '').trim();
          if (v && sources.indexOf(v) === -1) sources.push(v);
        }
      }
    } catch (e) {}
  }

  if (sources.length === 0) {
    sources = ["BOS Reguler", "BOS Kinerja", "Dana Komite", "Hibah / Lainnya"];
  }

  // Sinkronkan kembali _CONFIG_POS_DANA dengan tab yang aktif agar tidak ada tab hantu yang tertinggal
  try {
    var cfgSheet2 = ss.getSheetByName('_CONFIG_POS_DANA');
    if (cfgSheet2 && ss.getSheets().length > 1) {
      cfgSheet2.clear();
      cfgSheet2.appendRow(["Pos Sumber Dana"]);
      sources.forEach(function(s) {
        cfgSheet2.appendRow([s]);
      });
      cfgSheet2.hideSheet();
    }
  } catch (e) {}

  return sources;
}

function doGet(e) {
  try {
    var ss = SpreadsheetApp.getActiveSpreadsheet();
    var action = (e && e.parameter && e.parameter.action) || 'get_all';
    var allFundSources = getAllFundSources(ss);

    function extractAllRkasItems() {
      var allSheets = ss.getSheets();
      var rkasCandidateSheets = [];

      allSheets.forEach(function(s) {
        var n = s.getName().trim();
        var nLower = n.toLowerCase();
        if (nLower.indexOf('bku_') === 0) return;
        if (nLower === '_config_pos_dana') return;
        
        if (nLower.indexOf('rkas') !== -1 || nLower.indexOf('kertas') !== -1 || 
            nLower.indexOf('kerja') !== -1 || nLower.indexOf('anggaran') !== -1 || 
            nLower.indexOf('pagu') !== -1 || nLower.indexOf('rapbs') !== -1 || 
            nLower.indexOf('belanja') !== -1 || nLower.indexOf('kegiatan') !== -1) {
          rkasCandidateSheets.push(s);
        }
      });

      if (rkasCandidateSheets.length === 0) {
        allSheets.forEach(function(s) {
          var nLower = s.getName().trim().toLowerCase();
          if (nLower.indexOf('bku_') !== 0 && nLower !== '_config_pos_dana') {
            rkasCandidateSheets.push(s);
          }
        });
      }

      var items = [];
      rkasCandidateSheets.forEach(function(sheet) {
        var data = sheet.getDataRange().getValues();
        if (!data || data.length === 0) return;

        var bestHeaderRowIdx = 0;
        var maxScore = -1;
        var detectedCols = {
          uraian: 2, rek: 0, prog: 1, vol: 3, sat: 4, tarif: 5, jml: 6, fund: 7, id: -1, noUrut: -1
        };

        var scanLimit = Math.min(data.length, 25);
        for (var r = 0; r < scanLimit; r++) {
          var rowCells = data[r];
          if (!rowCells || rowCells.length === 0) continue;
          var score = 0;
          var tempCols = {
            uraian: -1, rek: -1, prog: -1, vol: -1, sat: -1, tarif: -1, jml: -1, fund: -1, id: -1, noUrut: -1
          };

          for (var c = 0; c < rowCells.length; c++) {
            var h = String(rowCells[c] || '').trim().toLowerCase();
            if (!h) continue;

            if (h.indexOf('tarif') !== -1 || h.indexOf('harga') !== -1 || h.indexOf('biaya') !== -1 || h.indexOf('price') !== -1) {
              tempCols.tarif = c;
              score += 4;
            } else if (h === 'satuan' || h === 'sat' || h === 'unit' || (h.indexOf('satuan') !== -1 && h.indexOf('tarif') === -1 && h.indexOf('harga') === -1)) {
              tempCols.sat = c;
              score += 4;
            } else if (h.indexOf('uraian') !== -1 || h.indexOf('kegiatan') !== -1 || h.indexOf('nama barang') !== -1 || h.indexOf('rincian') !== -1 || h.indexOf('deskripsi') !== -1 || h.indexOf('barang') !== -1) {
              tempCols.uraian = c;
              score += 3;
            } else if (h.indexOf('rekening') !== -1 || h.indexOf('kode rek') !== -1 || h.indexOf('kode akun') !== -1 || h.indexOf('akun') !== -1 || h.indexOf('mak') !== -1) {
              tempCols.rek = c;
              score += 2;
            } else if (h.indexOf('program') !== -1 || h.indexOf('kode prog') !== -1 || h.indexOf('snp') !== -1 || h.indexOf('standar') !== -1 || h.indexOf('komponen') !== -1) {
              tempCols.prog = c;
              score += 2;
            } else if (h.indexOf('vol') !== -1 || h.indexOf('kuantitas') !== -1 || h.indexOf('qty') !== -1 || h.indexOf('banyak') !== -1) {
              tempCols.vol = c;
              score += 2;
            } else if (h.indexOf('jumlah') !== -1 || h.indexOf('total') !== -1 || h.indexOf('pagu') !== -1 || h.indexOf('anggaran') !== -1) {
              tempCols.jml = c;
              score += 2;
            } else if (h.indexOf('sumber') !== -1 || h.indexOf('dana') !== -1 || h.indexOf('kas') !== -1) {
              tempCols.fund = c;
              score += 2;
            } else if (h === 'id' || h === 'kode id' || h.indexOf('id item') !== -1) {
              tempCols.id = c;
              score += 1;
            } else if (h.indexOf('no') !== -1 || h.indexOf('urut') !== -1) {
              tempCols.noUrut = c;
              score += 1;
            }
          }

          if (score > maxScore) {
            maxScore = score;
            bestHeaderRowIdx = r;
            for (var k in tempCols) {
              if (tempCols[k] !== -1) detectedCols[k] = tempCols[k];
            }
          }
        }

        var startRow = (maxScore >= 2) ? bestHeaderRowIdx + 1 : 0;
        
        var rawSheetName = sheet.getName();
        var defaultSheetFund = rawSheetName
          .replace(/^RKAS[_\s-]*/i, '')
          .replace(/^Kertas[_\s-]*Kerja[_\s-]*/i, '')
          .replace(/^KERTAS[_\s-]*KERJA[_\s-]*/i, '')
          .replace(/^Anggaran[_\s-]*/i, '')
          .replace(/^RAPBS[_\s-]*/i, '')
          .trim();
        if (!defaultSheetFund || defaultSheetFund === 'Semua' || defaultSheetFund === 'SEMUA') {
          defaultSheetFund = 'BOS Reguler';
        }

        for (var i = startRow; i < data.length; i++) {
          var row = data[i];
          if (!row || row.length === 0) continue;

          var uraianVal = detectedCols.uraian !== -1 && row[detectedCols.uraian] !== undefined 
            ? String(row[detectedCols.uraian]).trim() : '';
          
          if (!uraianVal) {
            for (var colIdx = 0; colIdx < row.length; colIdx++) {
              if (colIdx !== detectedCols.noUrut && colIdx !== detectedCols.vol && colIdx !== detectedCols.tarif && colIdx !== detectedCols.jml) {
                var cellTxt = String(row[colIdx] || '').trim();
                if (cellTxt.length > 2 && isNaN(cellTxt)) {
                  uraianVal = cellTxt;
                  break;
                }
              }
            }
          }

          var idVal = detectedCols.id !== -1 && row[detectedCols.id] !== undefined ? row[detectedCols.id] : '';

          if (!uraianVal && !idVal) continue;
          var uUpper = uraianVal.toUpperCase();
          if (uUpper.indexOf('TOTAL') === 0 || uUpper.indexOf('JUMLAH TOTAL') === 0 || 
              uUpper.indexOf('SUB TOTAL') === 0 || uUpper.indexOf('SUBTOTAL') === 0 || 
              uUpper.indexOf('REKAPITULASI') === 0 || uUpper.indexOf('PAGU TOTAL') === 0) {
            continue;
          }

          var tHarga = detectedCols.tarif !== -1 ? parseNumberVal(row[detectedCols.tarif]) : 0;
          var jlhPagu = detectedCols.jml !== -1 ? parseNumberVal(row[detectedCols.jml]) : 0;
          var volStr = (detectedCols.vol !== -1 && row[detectedCols.vol] !== undefined && String(row[detectedCols.vol]).trim() !== '') 
            ? String(row[detectedCols.vol]).trim() : '1';
          var vNum = parseNumberVal(volStr) || 1;

          if (jlhPagu === 0 && tHarga > 0) {
            jlhPagu = tHarga * vNum;
          } else if (tHarga === 0 && jlhPagu > 0) {
            tHarga = jlhPagu / vNum;
          }

          var srcName = (detectedCols.fund !== -1 && row[detectedCols.fund] && String(row[detectedCols.fund]).trim() !== '') 
            ? String(row[detectedCols.fund]).trim() : defaultSheetFund;
          
          if (srcName && allFundSources.indexOf(srcName) === -1) {
            allFundSources.push(srcName);
          }

          var rowId = parseInt(idVal);
          if (isNaN(rowId) || rowId <= 0) {
            rowId = (i * 100) + Math.floor(Math.random() * 90 + 10);
          }

          var noUrutVal = detectedCols.noUrut !== -1 && row[detectedCols.noUrut] !== undefined 
            ? String(row[detectedCols.noUrut]).trim() : String(items.length + 1);

          var rekVal = detectedCols.rek !== -1 && row[detectedCols.rek] !== undefined 
            ? String(row[detectedCols.rek]).trim() : '';

          var progVal = detectedCols.prog !== -1 && row[detectedCols.prog] !== undefined 
            ? String(row[detectedCols.prog]).trim() : '';

          var rawSatRkas = (detectedCols.sat !== -1 && row[detectedCols.sat] !== undefined) ? String(row[detectedCols.sat]).trim() : '';
          if (isRupiahOrNumeric(rawSatRkas)) {
            if (tHarga <= 0) tHarga = parseNumberVal(rawSatRkas);
            rawSatRkas = 'buah';
          }
          var satVal = sanitizeUnitString(rawSatRkas, false);

          items.push({
            id: rowId,
            noUrut: noUrutVal || String(items.length + 1),
            kodeRekening: rekVal,
            kodeProgram: progVal,
            uraian: uraianVal || ('Item Belanja ' + (items.length + 1)),
            volume: volStr,
            satuan: satVal,
            tarifHarga: tHarga,
            jumlah: jlhPagu,
            fundSource: srcName,
            isHeader: false,
            headerLevel: 0
          });
        }
      });

      return items;
    }

    if (action === 'get_rkas') {
      var rkasItems = extractAllRkasItems();
      return ContentService.createTextOutput(JSON.stringify({
        status: "SUCCESS",
        items: rkasItems,
        rkasItems: rkasItems,
        fundSources: allFundSources
      })).setMimeType(ContentService.MimeType.JSON);
    }

    var bkuSheets = ss.getSheets().filter(function(s) {
      var n = s.getName().trim();
      return n.indexOf('BKU_') === 0 && n !== 'BKU_Semua' && n !== 'SEMUA BKU';
    });

    if (bkuSheets.length === 0) {
      bkuSheets = ss.getSheets().filter(function(s) {
        var nLower = s.getName().trim().toLowerCase();
        return nLower !== '_config_pos_dana' && nLower.indexOf('rkas') === -1;
      });
    }

    var txList = [];
    bkuSheets.forEach(function(sheet) {
      var data = sheet.getDataRange().getValues();
      if (!data || data.length <= 1) return;

      // Cari baris header yang tepat dengan memindai 15 baris pertama
      var bestHeaderRowIdx = 0;
      var maxScore = -1;
      var colMap = {
        id: -1, date: -1, fund: -1, title: -1, vol: -1, sat: -1, price: -1, inc: -1, exp: -1, balance: -1, status: -1, role: -1, notes: -1
      };

      var scanLimit = Math.min(data.length, 15);
      for (var r = 0; r < scanLimit; r++) {
        var rowCells = data[r];
        if (!rowCells || rowCells.length === 0) continue;
        var score = 0;
        var tempCols = {
          id: -1, date: -1, fund: -1, title: -1, vol: -1, sat: -1, price: -1, inc: -1, exp: -1, balance: -1, status: -1, role: -1, notes: -1
        };

        for (var c = 0; c < rowCells.length; c++) {
          var h = String(rowCells[c] || '').trim().toLowerCase();
          if (!h) continue;

          if (h.indexOf('uraian') !== -1 || h.indexOf('keterangan') !== -1 || h.indexOf('deskripsi') !== -1 || 
              h.indexOf('keperluan') !== -1 || h.indexOf('nama barang') !== -1 || h.indexOf('transaksi') !== -1 || 
              h.indexOf('rincian') !== -1 || h.indexOf('belanja') !== -1) {
            tempCols.title = c;
            score += 4;
          } else if (h.indexOf('masuk') !== -1 || h.indexOf('terima') !== -1 || h.indexOf('penerimaan') !== -1 || 
                     h.indexOf('pemasukan') !== -1 || h.indexOf('debet') !== -1 || h.indexOf('debit') !== -1) {
            tempCols.inc = c;
            score += 3;
          } else if (h.indexOf('keluar') !== -1 || h.indexOf('pengeluaran') !== -1 || h.indexOf('kredit') !== -1) {
            tempCols.exp = c;
            score += 3;
          } else if (h.indexOf('tanggal') !== -1 || h.indexOf('tgl') !== -1 || h.indexOf('waktu') !== -1) {
            tempCols.date = c;
            score += 2;
          } else if (h.indexOf('sumber') !== -1 || h.indexOf('dana') !== -1 || h.indexOf('pos') !== -1) {
            tempCols.fund = c;
            score += 2;
          } else if (h === 'id' || h.indexOf('no id') !== -1 || h.indexOf('id transaksi') !== -1 || h === 'kode') {
            tempCols.id = c;
            score += 2;
          } else if (h.indexOf('vol') !== -1 || h.indexOf('qty') !== -1 || h.indexOf('banyak') !== -1 || h.indexOf('kuantitas') !== -1) {
            tempCols.vol = c;
            score += 2;
          } else if (h.indexOf('harga') !== -1 || h.indexOf('tarif') !== -1 || h.indexOf('price') !== -1 || h.indexOf('biaya') !== -1) {
            // HARGA SATUAN (RP) HARUS DIDETEKSI SEBELUM SATUAN!
            tempCols.price = c;
            score += 3;
          } else if (h === 'satuan' || h === 'sat' || h === 'unit' || (h.indexOf('satuan') !== -1 && h.indexOf('harga') === -1 && h.indexOf('tarif') === -1)) {
            // SATUAN HANYA BILA BUKAN HARGA SATUAN
            tempCols.sat = c;
            score += 2;
          } else if (h.indexOf('saldo') !== -1) {
            tempCols.balance = c;
            score += 1;
          } else if (h.indexOf('status') !== -1 || h.indexOf('verifikasi') !== -1 || h.indexOf('approval') !== -1) {
            tempCols.status = c;
            score += 1;
          } else if (h.indexOf('catatan') !== -1 || h.indexOf('bukti') !== -1 || h.indexOf('ket') !== -1) {
            tempCols.notes = c;
            score += 1;
          } else if (h.indexOf('catat') !== -1 || h.indexOf('pencatat') !== -1 || h.indexOf('role') !== -1) {
            tempCols.role = c;
            score += 1;
          }
        }

        if (score > maxScore) {
          maxScore = score;
          bestHeaderRowIdx = r;
          for (var k in tempCols) {
            if (tempCols[k] !== -1) colMap[k] = tempCols[k];
          }
        }
      }

      // Default fallback jika tidak terdeteksi dari header
      if (colMap.inc === -1 && colMap.exp === -1) {
        colMap.inc = 8;
        colMap.exp = 9;
      }
      if (colMap.title === -1) {
        colMap.title = 4;
      }

      var startRow = (maxScore >= 2) ? bestHeaderRowIdx + 1 : 1;

      for (var i = startRow; i < data.length; i++) {
        var row = data[i];
        if (!row || row.length === 0) continue;

        var rowTitle = (colMap.title !== -1 && row[colMap.title] !== undefined) ? String(row[colMap.title]).trim() : '';

        // Jika kolom uraian kosong, cari teks deskripsi di kolom lain baris ini
        if (!rowTitle) {
          for (var colIdx = 0; colIdx < row.length; colIdx++) {
            if (colIdx !== colMap.date && colIdx !== colMap.inc && colIdx !== colMap.exp && 
                colIdx !== colMap.vol && colIdx !== colMap.price && colIdx !== colMap.id && 
                colIdx !== colMap.balance) {
              var cellTxt = String(row[colIdx] || '').trim();
              if (cellTxt.length > 2 && isNaN(cellTxt)) {
                rowTitle = cellTxt;
                break;
              }
            }
          }
        }

        var pIncome = colMap.inc !== -1 ? parseNumberVal(row[colMap.inc]) : 0;
        var pExpense = colMap.exp !== -1 ? parseNumberVal(row[colMap.exp]) : 0;

        if (!rowTitle && pIncome === 0 && pExpense === 0) continue;

        var tUpper = rowTitle.toUpperCase();
        if (tUpper.indexOf('TOTAL') === 0 || tUpper.indexOf('JUMLAH TOTAL') === 0 || 
            tUpper.indexOf('SALDO AKHIR') === 0 || tUpper.indexOf('REKAPITULASI') === 0) {
          continue;
        }

        var tAmount = pIncome > 0 ? pIncome : pExpense;
        var tType = pIncome > 0 ? 'PEMASUKAN' : 'PENGELUARAN';

        if (!rowTitle) {
          rowTitle = (tType === 'PEMASUKAN') ? 'Penerimaan Kas' : 'Pengeluaran Kas';
        }

        var fSrc = (colMap.fund !== -1 && row[colMap.fund] && String(row[colMap.fund]).trim() !== '') 
          ? String(row[colMap.fund]).trim() 
          : (sheet.getName().replace(/^BKU[_\s-]*/i, '').trim() || 'BOS Reguler');
        if (!fSrc || fSrc === 'Semua') fSrc = 'BOS Reguler';
        
        var vVal = (colMap.vol !== -1 && row[colMap.vol] !== undefined && String(row[colMap.vol]).trim() !== '') ? parseNumberVal(row[colMap.vol]) : 1;
        var rawSVal = (colMap.sat !== -1 && row[colMap.sat] !== undefined) ? String(row[colMap.sat]).trim() : '';
        var pVal = (colMap.price !== -1 && row[colMap.price] !== undefined) ? parseNumberVal(row[colMap.price]) : 0;

        // Pastikan kolom Satuan berisi nama satuan (buah, lusin, siswa, dll), bukan nominal rupiah!
        if (isRupiahOrNumeric(rawSVal)) {
          if (pVal <= 0) {
            pVal = parseNumberVal(rawSVal);
          }
          rawSVal = (tType === 'PEMASUKAN') ? 'transaksi' : 'buah';
        }
        var sVal = sanitizeUnitString(rawSVal, tType === 'PEMASUKAN');

        if (pVal <= 0 && vVal > 0) {
          pVal = tAmount / vVal;
        }

        if (fSrc && allFundSources.indexOf(fSrc) === -1) allFundSources.push(fSrc);

        var dVal = colMap.date !== -1 ? row[colMap.date] : null;
        var dTime = Date.now();
        if (dVal instanceof Date) {
          dTime = dVal.getTime();
        } else if (typeof dVal === 'string' && dVal.length >= 8) {
          var parsed = Date.parse(dVal);
          if (!isNaN(parsed)) dTime = parsed;
        }

        var rowIdVal = (colMap.id !== -1 && row[colMap.id] !== undefined) ? parseInt(row[colMap.id]) : 0;
        if (isNaN(rowIdVal) || rowIdVal <= 0) {
          rowIdVal = i;
        }

        var rowNotes = (colMap.notes !== -1 && row[colMap.notes]) ? String(row[colMap.notes]).trim() : '';

        txList.push({
          id: rowIdVal,
          title: rowTitle,
          uraian: rowTitle,
          amount: tAmount,
          type: tType,
          fundSource: fSrc,
          category: 'Umum',
          volume: vVal || 1,
          unitName: sVal || 'buah',
          unitPrice: pVal || tAmount,
          date: dTime,
          notes: rowNotes,
          approvalStatus: (colMap.status !== -1 && row[colMap.status]) ? String(row[colMap.status]) : 'VERIFIED',
          recordedByRole: (colMap.role !== -1 && row[colMap.role]) ? String(row[colMap.role]) : 'Bendahara'
        });
      }
    });

    var allRkas = extractAllRkasItems();

    return ContentService.createTextOutput(JSON.stringify({
      status: "SUCCESS",
      transactions: txList,
      rkasItems: allRkas,
      items: allRkas,
      fundSources: allFundSources
    })).setMimeType(ContentService.MimeType.JSON);
  } catch (err) {
    return ContentService.createTextOutput(JSON.stringify({ status: "ERROR", message: err.toString() }))
      .setMimeType(ContentService.MimeType.JSON);
  }
}

function isRupiahOrNumeric(val) {
  if (val === null || val === undefined) return false;
  var s = String(val).trim().toLowerCase();
  if (s.indexOf('rp') === 0) return true;
  var digits = s.replace(/[^0-9]/g, '');
  if (digits.length > 0 && s.replace(/[0-9.,\s]/g, '').length === 0) return true;
  return false;
}

function sanitizeUnitString(rawSat, isIncome) {
  if (!rawSat) return isIncome ? 'transaksi' : 'buah';
  var s = String(rawSat).trim();
  var sLower = s.toLowerCase();
  if (isRupiahOrNumeric(s) || sLower === 'rp' || sLower === 'rupiah' || sLower === '-' || sLower === '0' || sLower === 'null') {
    return isIncome ? 'transaksi' : 'buah';
  }
  return s;
}

function parseNumberVal(val) {
  if (typeof val === 'number') return isNaN(val) ? 0 : val;
  if (!val) return 0;
  var s = String(val).trim();
  s = s.replace(/Rp\.?\s?/gi, '');
  if (s.indexOf('.') !== -1 && s.indexOf(',') !== -1) {
    s = s.replace(/\./g, '').replace(',', '.');
  } else if (s.indexOf('.') !== -1 && s.indexOf(',') === -1) {
    var parts = s.split('.');
    if (parts.length > 2 || (parts.length === 2 && parts[1].length === 3)) {
      s = s.replace(/\./g, '');
    }
  } else if (s.indexOf(',') !== -1 && s.indexOf('.') === -1) {
    var parts2 = s.split(',');
    if (parts2.length > 2 || (parts2.length === 2 && parts2[1].length === 3)) {
      s = s.replace(/,/g, '');
    } else {
      s = s.replace(',', '.');
    }
  }
  s = s.replace(/[^0-9.-]+/g, "");
  var num = parseFloat(s);
  return isNaN(num) ? 0 : num;
}

function formatDateVal(d) {
  if (!d) return Utilities.formatDate(new Date(), "Asia/Jakarta", "yyyy-MM-dd HH:mm");
  try {
    var dt = (typeof d === 'number') ? new Date(d) : ((d instanceof Date) ? d : new Date(d));
    if (isNaN(dt.getTime())) dt = new Date();
    return Utilities.formatDate(dt, "Asia/Jakarta", "yyyy-MM-dd HH:mm");
  } catch (e) {
    return Utilities.formatDate(new Date(), "Asia/Jakarta", "yyyy-MM-dd HH:mm");
  }
}

function purgeMixedSheets(ss) {
  var mixedNames = [
    'BKU_Semua', 'SEMUA BKU', 'Kas_Semua', 'KAS_SEMUA', 'Kas_Semua_Sumber_Dana',
    'Semua_Kas', 'Semua Kas', 'Semua_BKU', 'Semua BKU'
  ];
  mixedNames.forEach(function(name) {
    var sh = ss.getSheetByName(name);
    if (sh && ss.getSheets().length > 1) {
      try { ss.deleteSheet(sh); } catch(e) {}
    }
  });
}

function cleanupDefaultSheet(ss) {
  var defaultSheets = ['Sheet1', 'Sheet 1', 'Lembar1', 'Lembar 1'];
  if (ss.getSheets().length > 1) {
    defaultSheets.forEach(function(name) {
      var sh = ss.getSheetByName(name);
      if (sh && sh.getLastRow() <= 1 && ss.getSheets().length > 1) {
        try { ss.deleteSheet(sh); } catch(e) {}
      }
    });
  }
}
""".trimIndent()
    }

    override suspend fun exportToCsv(
        context: Context,
        transactions: List<TransactionEntity>
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val fileDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())
            val fileName = "BKU_Sekolah_${fileDateFormat.format(Date())}.csv"
            val csvWithBom = "\uFEFF" + buildCsvContent(transactions)

            // Selalu tulis ke cacheDir terlebih dahulu agar FileProvider selalu berhasil di semua versi Android
            val cacheFile = File(context.cacheDir, fileName)
            cacheFile.writeText(csvWithBom, Charsets.UTF_8)

            // Simpan juga salinan ke folder Download HP (Scoped Storage safe untuk Android 10+ & legacy)
            var savedPath = cacheFile.absolutePath
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    val resolver = context.contentResolver
                    val contentValues = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                        put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                    if (uri != null) {
                        resolver.openOutputStream(uri)?.use { out ->
                            out.write(csvWithBom.toByteArray(Charsets.UTF_8))
                        }
                        savedPath = "${android.os.Environment.DIRECTORY_DOWNLOADS}/$fileName"
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val publicDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                    if (publicDir != null && (publicDir.exists() || publicDir.mkdirs())) {
                        val publicFile = File(publicDir, fileName)
                        publicFile.writeText(csvWithBom, Charsets.UTF_8)
                        savedPath = publicFile.absolutePath
                        android.media.MediaScannerConnection.scanFile(
                            context,
                            arrayOf(publicFile.absolutePath),
                            arrayOf("text/csv")
                        ) { _, _ -> }
                    }
                }
            }

            // Share / Buka file via FileProvider Intent di Main thread
            val contentUri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                cacheFile
            )

            withContext(Dispatchers.Main) {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/csv"
                    putExtra(Intent.EXTRA_SUBJECT, "Laporan BKU Sekolah (CSV)")
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }

                val chooser = Intent.createChooser(shareIntent, "Simpan / Buka File CSV BKU").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            }

            val successMsg = "File CSV tersimpan di Download HP: $fileName"
            _syncState.value = SyncState.Success(successMsg)
            Result.success(savedPath)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal ekspor CSV", e)
            val err = "Gagal ekspor CSV: ${e.localizedMessage}"
            _syncState.value = SyncState.Error(err)
            Result.failure(e)
        }
    }

    suspend fun syncFundSources(
        webAppUrl: String,
        fundSources: List<String>
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val trimmedUrl = webAppUrl.trim()
        if (trimmedUrl.isBlank() || fundSources.isEmpty()) {
            return@withContext Result.success(true)
        }
        try {
            val payload = org.json.JSONObject().apply {
                put("action", "sync_fund_sources")
                val arr = org.json.JSONArray()
                fundSources.forEach { arr.put(it) }
                put("fundSources", arr)
            }
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val requestBody = payload.toString().toRequestBody(mediaType)
            val request = Request.Builder().url(trimmedUrl).post(requestBody).build()
            val response = okHttpClient.newCall(request).execute()
            Result.success(response.isSuccessful)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal sync Pos Sumber Dana ke Google Sheets", e)
            Result.failure(e)
        }
    }

    override suspend fun syncToGoogleSheets(
        webAppUrl: String,
        transactions: List<TransactionEntity>
    ): Result<Int> = syncToGoogleSheets(webAppUrl, transactions, emptyList())

    suspend fun syncToGoogleSheets(
        webAppUrl: String,
        transactions: List<TransactionEntity>,
        fundSources: List<String> = emptyList()
    ): Result<Int> = withContext(Dispatchers.IO) {
        val trimmedUrl = webAppUrl.trim()
        if (trimmedUrl.isBlank()) {
            val err = "URL Google Apps Script Web App belum diisi."
            _syncState.value = SyncState.Error(err)
            return@withContext Result.failure(IllegalArgumentException(err))
        }

        if (trimmedUrl.contains("docs.google.com/spreadsheets")) {
            val err = "URL yang dimasukkan adalah link Spreadsheet Google Sheets (docs.google.com). Gunakan URL Aplikasi Web dari Apps Script (https://script.google.com/macros/s/.../exec)."
            _syncState.value = SyncState.Error(err)
            return@withContext Result.failure(IllegalArgumentException(err))
        }

        _syncState.value = SyncState.Syncing
        try {
            val payload = org.json.JSONObject().apply {
                put("action", "sync_all")
                val arr = org.json.JSONArray()
                for (tx in transactions) {
                    val obj = org.json.JSONObject().apply {
                        put("id", tx.id)
                        put("title", tx.title)
                        put("amount", tx.amount)
                        put("type", tx.type)
                        put("fundSource", tx.fundSource)
                        put("category", tx.category)
                        put("volume", tx.volume)
                        put("unitName", tx.unitName)
                        put("unitPrice", tx.unitPrice)
                        put("date", tx.date)
                        put("notes", tx.notes)
                        put("receiptUri", tx.receiptUri ?: "")
                        put("approvalStatus", tx.approvalStatus)
                        put("recordedByRole", tx.recordedByRole)
                        put("createdAt", tx.createdAt)
                    }
                    arr.put(obj)
                }
                put("transactions", arr)

                if (fundSources.isNotEmpty()) {
                    val fsArr = org.json.JSONArray()
                    fundSources.forEach { fsArr.put(it) }
                    put("fundSources", fsArr)
                }
            }
            val jsonPayload = payload.toString()

            val mediaType = "application/json; charset=utf-8".toMediaType()
            val requestBody = jsonPayload.toRequestBody(mediaType)

            val request = Request.Builder()
                .url(trimmedUrl)
                .post(requestBody)
                .build()

            val response = okHttpClient.newCall(request).execute()
            val responseBodyStr = response.body?.string() ?: ""

            if (response.isSuccessful || response.code in 200..302) {
                if (responseBodyStr.trim().startsWith("<")) {
                    val err = "Gagal: Akses Google Apps Script memerlukan login. Pastikan opsi 'Who has access (Yang memiliki akses)' diset ke 'Anyone (Siapa saja)' saat Deploy Web App."
                    _syncState.value = SyncState.Error(err)
                    Result.failure(Exception(err))
                } else {
                    val msg = "Berhasil menyinkronkan ${transactions.size} transaksi BKU ke Tab masing-masing Sumber Dana di Google Sheets!"
                    _syncState.value = SyncState.Success(msg)
                    Result.success(transactions.size)
                }
            } else {
                val err = "Gagal sync ke Google Sheets (HTTP ${response.code}): $responseBodyStr"
                _syncState.value = SyncState.Error(err)
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal sync ke Google Sheets Web App", e)
            val err = "Error koneksi Google Sheets: ${e.localizedMessage}"
            _syncState.value = SyncState.Error(err)
            Result.failure(e)
        }
    }

    suspend fun syncRkasToGoogleSheets(
        webAppUrl: String,
        rkasItems: List<com.example.data.model.RkasItem>,
        fundSources: List<String> = emptyList()
    ): Result<Int> = withContext(Dispatchers.IO) {
        val trimmedUrl = webAppUrl.trim()
        if (trimmedUrl.isBlank()) {
            val err = "URL Google Apps Script Web App belum diisi."
            _syncState.value = SyncState.Error(err)
            return@withContext Result.failure(IllegalArgumentException(err))
        }

        if (trimmedUrl.contains("docs.google.com/spreadsheets")) {
            val err = "URL yang dimasukkan adalah link Spreadsheet Google Sheets (docs.google.com). Gunakan URL Aplikasi Web dari Apps Script (https://script.google.com/macros/s/.../exec)."
            _syncState.value = SyncState.Error(err)
            return@withContext Result.failure(IllegalArgumentException(err))
        }

        _syncState.value = SyncState.Syncing
        try {
            val payload = org.json.JSONObject().apply {
                put("action", "sync_rkas")
                val arr = org.json.JSONArray()
                for (it in rkasItems) {
                    val obj = org.json.JSONObject().apply {
                        put("id", it.id)
                        put("noUrut", it.noUrut)
                        put("kodeRekening", it.kodeRekening)
                        put("kodeProgram", it.kodeProgram)
                        put("uraian", it.uraian)
                        put("volume", it.volume)
                        put("satuan", it.satuan)
                        put("tarifHarga", it.tarifHarga)
                        put("jumlah", it.jumlah)
                        put("fundSource", it.fundSource)
                        put("isHeader", it.isHeader)
                        put("headerLevel", it.headerLevel)
                    }
                    arr.put(obj)
                }
                put("rkasItems", arr)

                if (fundSources.isNotEmpty()) {
                    val fsArr = org.json.JSONArray()
                    fundSources.forEach { fsArr.put(it) }
                    put("fundSources", fsArr)
                }
            }
            val jsonPayload = payload.toString()

            val mediaType = "application/json; charset=utf-8".toMediaType()
            val requestBody = jsonPayload.toRequestBody(mediaType)

            val request = Request.Builder()
                .url(trimmedUrl)
                .post(requestBody)
                .build()

            val response = okHttpClient.newCall(request).execute()
            val responseBodyStr = response.body?.string() ?: ""

            if (response.isSuccessful || response.code in 200..302) {
                if (responseBodyStr.trim().startsWith("<")) {
                    val err = "Gagal: Akses Google Apps Script memerlukan login. Pastikan opsi 'Who has access (Yang memiliki akses)' diset ke 'Anyone (Siapa saja)' saat Deploy Web App."
                    _syncState.value = SyncState.Error(err)
                    Result.failure(Exception(err))
                } else {
                    val msg = "Berhasil menyinkronkan ${rkasItems.size} item RKAS ke Tab masing-masing Sumber Dana di Google Sheets!"
                    _syncState.value = SyncState.Success(msg)
                    Result.success(rkasItems.size)
                }
            } else {
                val err = "Gagal sync RKAS ke Google Sheets (HTTP ${response.code}): $responseBodyStr"
                _syncState.value = SyncState.Error(err)
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal sync RKAS ke Google Sheets Web App", e)
            val err = "Error koneksi Google Sheets: ${e.localizedMessage}"
            _syncState.value = SyncState.Error(err)
            Result.failure(e)
        }
    }

    suspend fun fetchRkasFromGoogleSheets(webAppUrl: String): Result<List<com.example.data.model.RkasItem>> = withContext(Dispatchers.IO) {
        if (webAppUrl.isBlank()) {
            val err = "URL Google Apps Script Web App belum diisi."
            _syncState.value = SyncState.Error(err)
            return@withContext Result.failure(IllegalArgumentException(err))
        }

        _syncState.value = SyncState.Syncing
        try {
            val fetchUrl = if (webAppUrl.contains("?")) "$webAppUrl&action=get_rkas" else "$webAppUrl?action=get_rkas"

            val request = Request.Builder()
                .url(fetchUrl.trim())
                .get()
                .build()

            val response = okHttpClient.newCall(request).execute()
            val responseBodyStr = response.body?.string() ?: ""

            if (response.isSuccessful) {
                if (responseBodyStr.trim().startsWith("<")) {
                    val err = "Gagal: URL Google Sheets mengembalikan HTML. Pastikan Akses diset ke 'Anyone' (Siapa Saja) di Apps Script."
                    _syncState.value = SyncState.Error(err)
                    Result.failure(Exception(err))
                } else {
                    val trimmed = responseBodyStr.trim()
                    val fetchedList: List<com.example.data.model.RkasItem> = if (trimmed.startsWith("{")) {
                        val jsonObj = org.json.JSONObject(trimmed)
                        val itemsArr = jsonObj.optJSONArray("items")
                            ?: jsonObj.optJSONArray("rkasItems")
                            ?: jsonObj.optJSONArray("data")
                            ?: org.json.JSONArray()
                        val list = mutableListOf<com.example.data.model.RkasItem>()
                        for (i in 0 until itemsArr.length()) {
                            val it = itemsArr.getJSONObject(i)
                            
                            val rawTarif = it.opt("tarifHarga") ?: it.opt("tarif") ?: it.opt("harga")
                            val tarif = when (rawTarif) {
                                is Number -> rawTarif.toDouble()
                                is String -> rawTarif.replace("[^0-9.-]".toRegex(), "").toDoubleOrNull() ?: 0.0
                                else -> 0.0
                            }

                            val rawVol = it.opt("volume")?.toString() ?: "1"
                            val volNum = rawVol.replace("[^0-9.-]".toRegex(), "").toDoubleOrNull() ?: 1.0

                            val rawJumlah = it.opt("jumlah") ?: it.opt("pagu") ?: it.opt("total")
                            var jlh = when (rawJumlah) {
                                is Number -> rawJumlah.toDouble()
                                is String -> rawJumlah.replace("[^0-9.-]".toRegex(), "").toDoubleOrNull() ?: 0.0
                                else -> 0.0
                            }
                            if (jlh == 0.0 && tarif > 0.0) {
                                jlh = tarif * volNum
                            } else if (tarif == 0.0 && jlh > 0.0 && volNum > 0) {
                                // back-calculate tarif if only total given
                            }

                            val fundSrc = it.optString("fundSource", "").ifBlank {
                                it.optString("sumberDana", "BOS Reguler")
                            }

                            val uraianVal = it.optString("uraian", "").ifBlank {
                                it.optString("kegiatan", "").ifBlank {
                                    it.optString("namaBarang", "Item Belanja ${i + 1}")
                                }
                            }

                            val rawSat = it.optString("satuan", "buah").trim()
                            val cleanSat = if (rawSat.isNotBlank() && !rawSat.matches(Regex("^[0-9.]+$")) && rawSat != rawVol) {
                                rawSat
                            } else {
                                "buah"
                            }

                            list.add(
                                com.example.data.model.RkasItem(
                                    id = it.optInt("id", (i + 1) * 100),
                                    noUrut = it.optString("noUrut", "${i + 1}"),
                                    kodeRekening = it.optString("kodeRekening", it.optString("rekening", "")),
                                    kodeProgram = it.optString("kodeProgram", it.optString("program", "")),
                                    uraian = uraianVal,
                                    volume = rawVol,
                                    satuan = cleanSat,
                                    tarifHarga = tarif,
                                    jumlah = jlh,
                                    fundSource = fundSrc,
                                    isHeader = it.optBoolean("isHeader", false),
                                    headerLevel = it.optInt("headerLevel", 0)
                                )
                            )
                        }
                        list
                    } else if (trimmed.startsWith("[")) {
                        val itemsArr = org.json.JSONArray(trimmed)
                        val list = mutableListOf<com.example.data.model.RkasItem>()
                        for (i in 0 until itemsArr.length()) {
                            val it = itemsArr.getJSONObject(i)
                            list.add(
                                com.example.data.model.RkasItem(
                                    id = it.optInt("id", i + 1),
                                    noUrut = it.optString("noUrut", "${i + 1}"),
                                    kodeRekening = it.optString("kodeRekening", ""),
                                    kodeProgram = it.optString("kodeProgram", ""),
                                    uraian = it.optString("uraian", "Item ${i + 1}"),
                                    volume = it.optString("volume", "1"),
                                    satuan = it.optString("satuan", "buah"),
                                    tarifHarga = it.optDouble("tarifHarga", 0.0),
                                    jumlah = it.optDouble("jumlah", 0.0),
                                    fundSource = it.optString("fundSource", "BOS Reguler")
                                )
                            )
                        }
                        list
                    } else {
                        val itemListType = Types.newParameterizedType(List::class.java, com.example.data.model.RkasItem::class.java)
                        val adapter = moshi.adapter<List<com.example.data.model.RkasItem>>(itemListType)
                        adapter.fromJson(responseBodyStr) ?: emptyList()
                    }

                    val msg = "Berhasil mengunduh ${fetchedList.size} item RKAS (revisi) dari Google Sheets!"
                    _syncState.value = SyncState.Success(msg)
                    Result.success(fetchedList)
                }
            } else {
                val err = "Gagal mengambil data RKAS dari Google Sheets (HTTP ${response.code})"
                _syncState.value = SyncState.Error(err)
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal fetch RKAS dari Google Sheets Web App", e)
            val err = "Error koneksi Google Sheets: ${e.localizedMessage}"
            _syncState.value = SyncState.Error(err)
            Result.failure(e)
        }
    }

    suspend fun fetchDetailedFromGoogleSheets(
        webAppUrl: String,
        secretFundSources: Set<String> = emptySet()
    ): Result<SyncFetchResult> = withContext(Dispatchers.IO) {
        if (webAppUrl.isBlank()) {
            val err = "URL Google Apps Script Web App belum diisi."
            _syncState.value = SyncState.Error(err)
            return@withContext Result.failure(IllegalArgumentException(err))
        }

        _syncState.value = SyncState.Syncing
        try {
            val fetchUrl = if (webAppUrl.contains("?")) "$webAppUrl&action=get_all" else "$webAppUrl?action=get_all"

            val request = Request.Builder()
                .url(fetchUrl.trim())
                .get()
                .build()

            val response = okHttpClient.newCall(request).execute()
            val responseBodyStr = response.body?.string() ?: ""

            if (response.isSuccessful) {
                if (responseBodyStr.trim().startsWith("<")) {
                    val err = "Gagal: URL Google Sheets mengembalikan HTML. Pastikan Akses diset ke 'Anyone' (Siapa Saja) di Apps Script."
                    _syncState.value = SyncState.Error(err)
                    Result.failure(Exception(err))
                } else {
                    val trimmed = responseBodyStr.trim()
                    val fetchedList = mutableListOf<TransactionEntity>()
                    val fundSourcesList = mutableListOf<String>()

                    if (trimmed.startsWith("{")) {
                        val jsonObj = org.json.JSONObject(trimmed)
                        if (jsonObj.optString("status") == "ERROR") {
                            val errMsg = jsonObj.optString("message", "Error dari Google Sheets Apps Script")
                            _syncState.value = SyncState.Error(errMsg)
                            return@withContext Result.failure(Exception(errMsg))
                        }

                        val txArr = jsonObj.optJSONArray("transactions") ?: org.json.JSONArray()
                        for (i in 0 until txArr.length()) {
                            val it = txArr.getJSONObject(i)
                            val vol = it.optDouble("volume", 1.0)
                            val rawSat = it.optString("unitName", it.optString("satuan", "buah")).trim()
                            var price = it.optDouble("unitPrice", 0.0)
                            val amt = it.optDouble("amount", 0.0)
                            val isIncome = it.optString("type") == "PEMASUKAN"

                            val isRupiahOrNum = rawSat.startsWith("Rp", ignoreCase = true) || rawSat.matches(Regex("^[0-9.,\\s]+$"))
                            if (isRupiahOrNum && price <= 0.0) {
                                val extracted = rawSat.replace("[^0-9.]".toRegex(), "").toDoubleOrNull() ?: 0.0
                                if (extracted > 0.0) price = extracted
                            }
                            val cleanSat = if (isRupiahOrNum || rawSat.isBlank()) {
                                if (isIncome) "transaksi" else "buah"
                            } else {
                                rawSat
                            }

                            val rawStatus = it.optString("approvalStatus", "VERIFIED")
                            val cleanStatus = when {
                                rawStatus.contains("PENDING", ignoreCase = true) || rawStatus.contains("MENUNGGU", ignoreCase = true) -> "PENDING_APPROVAL"
                                rawStatus.contains("TOLAK", ignoreCase = true) -> "DITOLAK"
                                else -> "VERIFIED"
                            }
                            val rawRole = it.optString("recordedByRole", "Bendahara")
                            val cleanRole = if (rawRole.contains("kepala", ignoreCase = true) || rawRole.contains("kepsek", ignoreCase = true)) "Kepala Sekolah" else "Bendahara"

                            val rawTitle = it.optString("title", "").ifBlank {
                                it.optString("uraian", "").ifBlank {
                                    it.optString("keterangan", if (amt > 0) (if (it.optString("type") == "PEMASUKAN") "Penerimaan Kas" else "Pengeluaran Kas") else "")
                                }
                            }

                            fetchedList.add(
                                TransactionEntity(
                                    id = it.optInt("id", 0),
                                    title = rawTitle.ifBlank { if (it.optString("type") == "PEMASUKAN") "Penerimaan Kas" else "Pengeluaran Kas" },
                                    amount = amt,
                                    type = it.optString("type", "PENGELUARAN"),
                                    fundSource = it.optString("fundSource", "BOS Reguler"),
                                    category = it.optString("category", "Umum"),
                                    volume = vol,
                                    unitName = cleanSat,
                                    unitPrice = if (price > 0) price else (if (vol > 0) amt / vol else amt),
                                    date = it.optLong("date", System.currentTimeMillis()),
                                    notes = it.optString("notes", ""),
                                    receiptUri = it.optString("receiptUri", null.toString()).takeIf { s -> s != "null" && s.isNotBlank() },
                                    approvalStatus = cleanStatus,
                                    recordedByRole = cleanRole,
                                    createdAt = it.optLong("createdAt", System.currentTimeMillis())
                                )
                            )
                        }

                        val fsArr = jsonObj.optJSONArray("fundSources")
                        if (fsArr != null) {
                            for (j in 0 until fsArr.length()) {
                                val fs = fsArr.optString(j, "").trim()
                                if (fs.isNotBlank() && !fundSourcesList.contains(fs)) {
                                    fundSourcesList.add(fs)
                                }
                            }
                        }
                    } else {
                        val txListType = Types.newParameterizedType(List::class.java, TransactionEntity::class.java)
                        val adapter = moshi.adapter<List<TransactionEntity>>(txListType)
                        val list = adapter.fromJson(responseBodyStr) ?: emptyList()
                        fetchedList.addAll(list)
                    }

                    // Sinkronkan dan gabungkan transaksi dari Google Sheets dengan aman ke database lokal
                    val localTransactions = transactionDao.getAllTransactionsSync()
                    val localMapById = localTransactions.associateBy { it.id }
                    val matchedLocalIds = mutableSetOf<Int>()

                    val secretLowerSet = secretFundSources.map { it.trim().lowercase() }.toSet()

                    fetchedList.forEach { tx ->
                        val src = tx.fundSource.trim()
                        if (src.lowercase() in secretLowerSet) {
                            return@forEach
                        }
                        if (src.isNotBlank() && !fundSourcesList.contains(src)) {
                            fundSourcesList.add(src)
                        }

                        // Cek apakah transaksi sudah ada secara lokal berdasarkan konten yang sama
                        val matchByContent = localTransactions.find { local ->
                            local.title.trim().equals(tx.title.trim(), ignoreCase = true) &&
                            local.amount == tx.amount &&
                            local.fundSource.trim().equals(tx.fundSource.trim(), ignoreCase = true) &&
                            local.type == tx.type &&
                            kotlin.math.abs(local.date - tx.date) < 86400000L
                        }

                        val matchById = localMapById[tx.id]

                        val targetTx = when {
                            matchByContent != null -> {
                                matchedLocalIds.add(matchByContent.id)
                                // Transaksi sudah ada, perbarui judul, status, volume, harga satuan, dan catatan dari Google Sheets
                                matchByContent.copy(
                                    title = if (tx.title.isNotBlank()) tx.title else matchByContent.title,
                                    amount = tx.amount,
                                    type = tx.type,
                                    fundSource = tx.fundSource,
                                    approvalStatus = tx.approvalStatus,
                                    volume = tx.volume,
                                    unitName = tx.unitName,
                                    unitPrice = tx.unitPrice,
                                    notes = if (tx.notes.isNotBlank()) tx.notes else matchByContent.notes,
                                    recordedByRole = tx.recordedByRole
                                )
                            }
                            matchById != null -> {
                                matchedLocalIds.add(matchById.id)
                                // ID sama: perbarui judul, nominal, volume, harga satuan, dan catatan dari Google Sheets
                                if (matchById.title.trim().equals(tx.title.trim(), ignoreCase = true) || matchById.amount == tx.amount) {
                                    matchById.copy(
                                        title = if (tx.title.isNotBlank()) tx.title else matchById.title,
                                        amount = tx.amount,
                                        type = tx.type,
                                        fundSource = tx.fundSource,
                                        approvalStatus = tx.approvalStatus,
                                        volume = tx.volume,
                                        unitName = tx.unitName,
                                        unitPrice = tx.unitPrice,
                                        notes = if (tx.notes.isNotBlank()) tx.notes else matchById.notes,
                                        recordedByRole = tx.recordedByRole
                                    )
                                } else {
                                    tx.copy(id = 0)
                                }
                            }
                            else -> {
                                // Transaksi baru dari Google Sheets / perangkat lain
                                tx
                            }
                        }

                        val insertedId = transactionDao.insertTransaction(targetTx)
                        if (targetTx.id > 0) {
                            matchedLocalIds.add(targetTx.id)
                        } else if (insertedId > 0) {
                            matchedLocalIds.add(insertedId.toInt())
                        }
                    }

                    // Sinkronkan penghapusan: Jika suatu transaksi dihapus di Google Sheets, hapus juga dari HP
                    val now = System.currentTimeMillis()
                    val localToDelete = localTransactions.filter { localTx ->
                        // Pos rahasia milik Kepala Sekolah tidak pernah dihapus oleh sync Google Sheets
                        if (localTx.fundSource in secretFundSources) return@filter false

                        // Jika transaksi cocok dengan data Google Sheets yang aktif, jangan hapus
                        if (localTx.id in matchedLocalIds) return@filter false

                        // Cek ulang apakah ada kecocokan konten dengan fetchedList
                        val hasMatchInFetched = fetchedList.any { fetched ->
                            (fetched.id > 0 && fetched.id == localTx.id) ||
                            (localTx.title.trim().equals(fetched.title.trim(), ignoreCase = true) &&
                             localTx.amount == fetched.amount &&
                             localTx.fundSource.trim().equals(fetched.fundSource.trim(), ignoreCase = true) &&
                             localTx.type == fetched.type &&
                             kotlin.math.abs(localTx.date - fetched.date) < 86400000L)
                        }
                        if (hasMatchInFetched) return@filter false

                        // Beri toleransi 15 detik untuk transaksi yang baru dibuat secara lokal di HP ini
                        val isRecentlyCreated = (now - localTx.createdAt) < 15_000L
                        if (isRecentlyCreated) return@filter false

                        // Transaksi ini telah dihapus di Google Sheets
                        true
                    }

                    localToDelete.forEach { txToDelete ->
                        transactionDao.deleteTransaction(txToDelete)
                    }

                    val deletedMsg = if (localToDelete.isNotEmpty()) ", ${localToDelete.size} transaksi dihapus" else ""
                    val msg = "Sinkronisasi Google Sheets berhasil: ${fetchedList.size} transaksi aktif$deletedMsg & ${fundSourcesList.size} Pos Kas"
                    _syncState.value = SyncState.Success(msg)
                    Result.success(SyncFetchResult(fetchedList, fundSourcesList))
                }
            } else {
                val err = "Gagal mengambil data dari Google Sheets (HTTP ${response.code})"
                _syncState.value = SyncState.Error(err)
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal fetch dari Google Sheets Web App", e)
            val err = "Error koneksi Google Sheets: ${e.localizedMessage}"
            _syncState.value = SyncState.Error(err)
            Result.failure(e)
        }
    }

    override suspend fun fetchFromGoogleSheets(webAppUrl: String): Result<List<TransactionEntity>> = withContext(Dispatchers.IO) {
        val result = fetchDetailedFromGoogleSheets(webAppUrl)
        if (result.isSuccess) {
            Result.success(result.getOrNull()?.transactions ?: emptyList())
        } else {
            Result.failure(result.exceptionOrNull() ?: Exception("Unknown error"))
        }
    }

    fun getAppsScriptTemplateCode(): String {
        return APPS_SCRIPT_TEMPLATE
    }
}
