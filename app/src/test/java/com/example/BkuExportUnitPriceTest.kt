package com.example

import com.example.data.model.SchoolProfile
import com.example.data.model.TransactionEntity
import com.example.data.model.effectiveUnitName
import com.example.data.model.effectiveUnitPrice
import com.example.data.model.effectiveVolume
import com.example.data.repository.GoogleSheetsSyncRepository
import com.example.ui.screens.buildBkuPrintHtml
import com.example.viewmodel.TransactionWithBalance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BkuExportUnitPriceTest {

    @Test
    fun testEffectiveUnitPriceAndUnitNameFallbacks() {
        val explicitTx = TransactionEntity(
            id = 1,
            title = "Kertas HVS A4",
            amount = 250000.0,
            type = "PENGELUARAN",
            fundSource = "BOS Reguler",
            volume = 5.0,
            unitName = "rim",
            unitPrice = 50000.0
        )
        assertEquals(5.0, explicitTx.effectiveVolume(), 0.001)
        assertEquals("rim", explicitTx.effectiveUnitName())
        assertEquals(50000.0, explicitTx.effectiveUnitPrice(), 0.001)

        val legacyRupiahUnitTx = TransactionEntity(
            id = 2,
            title = "Spidol Papan Tulis",
            amount = 150000.0,
            type = "PENGELUARAN",
            fundSource = "BOS Reguler",
            volume = 2.0,
            unitName = "Rp 75.000",
            unitPrice = 0.0
        )
        assertEquals("buah", legacyRupiahUnitTx.effectiveUnitName())
        assertEquals(75000.0, legacyRupiahUnitTx.effectiveUnitPrice(), 0.001)

        val computedFromAmountTx = TransactionEntity(
            id = 3,
            title = "Konsumsi Rapat",
            amount = 100000.0,
            type = "PENGELUARAN",
            fundSource = "BOS Reguler",
            volume = 4.0,
            unitName = "kotak",
            unitPrice = 0.0
        )
        assertEquals("kotak", computedFromAmountTx.effectiveUnitName())
        assertEquals(25000.0, computedFromAmountTx.effectiveUnitPrice(), 0.001)

        val incomeZeroVolTx = TransactionEntity(
            id = 4,
            title = "Penerimaan Dana BOS",
            amount = 5000000.0,
            type = "PEMASUKAN",
            fundSource = "BOS Reguler",
            volume = 0.0,
            unitName = "",
            unitPrice = 0.0
        )
        assertEquals(1.0, incomeZeroVolTx.effectiveVolume(), 0.001)
        assertEquals("transaksi", incomeZeroVolTx.effectiveUnitName())
        assertEquals(5000000.0, incomeZeroVolTx.effectiveUnitPrice(), 0.001)
    }

    @Test
    fun testBuildCsvContent_includesUnitPriceChronologicalOrderAndRunningBalance() {
        val txs = listOf(
            // Deliberately out of chronological order
            TransactionEntity(
                id = 20,
                title = "Beli Buku \"Panduan\", Edisi Baru",
                amount = 250000.0,
                type = "PENGELUARAN",
                fundSource = "BOS Reguler",
                volume = 5.0,
                unitName = "eksemplar",
                unitPrice = 50000.0,
                date = 1731400002000L,
                notes = "Vol: 5 eksemplar • Nota terlampir",
                approvalStatus = "VERIFIED",
                recordedByRole = "Bendahara"
            ),
            TransactionEntity(
                id = 10,
                title = "Pencairan BOS Tahap 1",
                amount = 1000000.0,
                type = "PEMASUKAN",
                fundSource = "BOS Reguler",
                volume = 1.0,
                unitName = "tahap",
                unitPrice = 1000000.0,
                date = 1731400001000L,
                notes = "Transfer Bank",
                approvalStatus = "VERIFIED",
                recordedByRole = "Kepala Sekolah"
            ),
            TransactionEntity(
                id = 30,
                title = "Pembelian Ditolak",
                amount = 300000.0,
                type = "PENGELUARAN",
                fundSource = "BOS Reguler",
                volume = 3.0,
                unitName = "paket",
                unitPrice = 0.0,
                date = 1731400003000L,
                notes = "Tidak disetujui",
                approvalStatus = "DITOLAK",
                recordedByRole = "Bendahara"
            )
        )

        val csv = GoogleSheetsSyncRepository.buildCsvContent(txs)
        val lines = csv.trimEnd('\n').split("\n")
        assertEquals(4, lines.size)

        val header = lines[0]
        assertTrue(header.contains("Harga Satuan (Rp)"))
        assertTrue(header.contains("Saldo (Rp)"))
        assertEquals(
            "No,ID,Tanggal,Sumber Dana,Tipe,Uraian Transaksi,Volume,Satuan,Harga Satuan (Rp),Penerimaan (Rp),Pengeluaran (Rp),Saldo (Rp),Status Approval,Pencatat,Catatan",
            header
        )

        // Row 1 (earliest): ID 10 PEMASUKAN 1,000,000 -> Harga Satuan 1000000, Saldo 1000000
        assertTrue(lines[1].startsWith("1,10,"))
        assertTrue(lines[1].contains(",1,\"tahap\",1000000,1000000,0,1000000,"))

        // Row 2: ID 20 PENGELUARAN 250,000 (5 x 50,000) -> Saldo 750000, escaped quotes, stripped "Vol:" prefix
        assertTrue(lines[2].startsWith("2,20,"))
        assertTrue(lines[2].contains("\"Beli Buku \"\"Panduan\"\", Edisi Baru\""))
        assertTrue(lines[2].contains(",5,\"eksemplar\",50000,0,250000,750000,"))
        assertTrue(lines[2].endsWith("\"Nota terlampir\""))

        // Row 3: ID 30 DITOLAK -> unitPrice fallback 300000 / 3 = 100000, Saldo remains 750000
        assertTrue(lines[3].startsWith("3,30,"))
        assertTrue(lines[3].contains(",3,\"paket\",100000,0,300000,750000,\"DITOLAK\""))
    }

    @Test
    fun testBuildBkuPrintHtml_includesHargaSatuanColumnAndEscapesHtml() {
        val tx1 = TransactionEntity(
            id = 1,
            title = "Kertas & Tinta <Printer>",
            amount = 250000.0,
            type = "PENGELUARAN",
            fundSource = "BOS Reguler",
            volume = 5.0,
            unitName = "rim",
            unitPrice = 50000.0,
            date = 1731400001000L,
            recordedByRole = "Bendahara"
        )
        val tx2 = TransactionEntity(
            id = 2,
            title = "Spidol Papan",
            amount = 150000.0,
            type = "PENGELUARAN",
            fundSource = "BOS Reguler",
            volume = 2.0,
            unitName = "buah",
            unitPrice = 0.0,
            date = 1731400002000L,
            recordedByRole = "Kepala Sekolah"
        )

        val html = buildBkuPrintHtml(
            selectedFundSource = "BOS Reguler",
            schoolProfile = SchoolProfile(schoolName = "SDN 33"),
            listWithRunningBalance = listOf(
                TransactionWithBalance(tx1, -250000.0),
                TransactionWithBalance(tx2, -400000.0)
            ),
            totalIncome = 0.0,
            totalExpense = 400000.0,
            netBalance = -400000.0
        )

        assertTrue(html.contains("@page { size: A4 landscape;"))
        assertTrue(html.contains(">Harga Satuan</th>"))
        assertTrue(html.contains("Kertas &amp; Tinta &lt;Printer&gt;"))
        assertTrue(html.contains("50.000"))
        assertTrue(html.contains("75.000"))
    }
}
