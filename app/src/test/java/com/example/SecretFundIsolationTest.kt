package com.example

import com.example.data.model.AppBackupData
import com.example.data.model.FundSourceDefaults
import com.example.data.model.FundSourceModel
import com.example.data.model.SchoolProfile
import com.example.data.model.TransactionEntity
import com.example.data.model.UserRole
import com.example.util.VoiceTransactionParser
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretFundIsolationTest {

    private val moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    @Test
    fun testRoleVisibility_secretFundOnlyVisibleToKepalaSekolah() {
        val allFunds = FundSourceDefaults.DEFAULT_FUND_MODELS + listOf(
            FundSourceModel(name = "Dana Taktis Kepsek", isSecret = true)
        )

        val kepsekVisible = allFunds.map { it.name }
        val bendaharaVisible = allFunds.filter { !it.isSecret }.map { it.name }

        assertTrue(kepsekVisible.contains("Dana Taktis Kepsek"))
        assertFalse(bendaharaVisible.contains("Dana Taktis Kepsek"))
    }

    @Test
    fun testVoiceParser_cannotMatchSecretFundForBendahara() {
        val allFunds = listOf(
            FundSourceModel("BOS Reguler", isSecret = false),
            FundSourceModel("BOS Kinerja", isSecret = false),
            FundSourceModel("Dana Taktis Kepsek", isSecret = true)
        )

        val bendaharaFunds = allFunds.filter { !it.isSecret }.map { it.name }
        val kepsekFunds = allFunds.map { it.name }

        val utterance = "Beli konsumsi rapat 5 kotak harga 25 ribu dari Dana Taktis Kepsek"

        val bendaharaParsed = VoiceTransactionParser.parse(utterance, bendaharaFunds)
        assertFalse(bendaharaParsed.fundSource.equals("Dana Taktis Kepsek", ignoreCase = true))

        val kepsekParsed = VoiceTransactionParser.parse(utterance, kepsekFunds)
        assertEquals("Dana Taktis Kepsek", kepsekParsed.fundSource)
    }

    @Test
    fun testBackupFiltering_excludesSecretFundsForBendaharaAndPreservesForKepsek() {
        val funds = listOf(
            FundSourceModel("BOS Reguler", isSecret = false),
            FundSourceModel("Dana Taktis Kepsek", isSecret = true)
        )
        val txs = listOf(
            TransactionEntity(
                id = 1,
                title = "Belanja ATK",
                amount = 200000.0,
                type = "PENGELUARAN",
                fundSource = "BOS Reguler"
            ),
            TransactionEntity(
                id = 2,
                title = "Operasional Khusus",
                amount = 1500000.0,
                type = "PENGELUARAN",
                fundSource = "Dana Taktis Kepsek"
            )
        )

        fun buildBackupForRole(role: UserRole): AppBackupData {
            val isKepsek = role == UserRole.KEPALA_SEKOLAH
            val secretNames = funds.filter { it.isSecret }.map { it.name }.toSet()
            val filteredTxs = if (isKepsek) txs else txs.filter { it.fundSource !in secretNames }
            val filteredFunds = if (isKepsek) funds else funds.filter { !it.isSecret }
            return AppBackupData(
                version = 2,
                timestamp = 1731400000000L,
                appVersion = "7.1",
                schoolProfile = SchoolProfile(),
                transactions = filteredTxs,
                customFundSources = filteredFunds
            )
        }

        val bendaharaBackup = buildBackupForRole(UserRole.BENDAHARA)
        assertEquals(1, bendaharaBackup.transactions.size)
        assertEquals("BOS Reguler", bendaharaBackup.transactions[0].fundSource)
        assertEquals(1, bendaharaBackup.customFundSources.size)
        assertFalse(bendaharaBackup.customFundSources.any { it.isSecret })

        val kepsekBackup = buildBackupForRole(UserRole.KEPALA_SEKOLAH)
        assertEquals(2, kepsekBackup.transactions.size)
        assertEquals(2, kepsekBackup.customFundSources.size)
        assertTrue(kepsekBackup.customFundSources.any { it.name == "Dana Taktis Kepsek" && it.isSecret })

        val adapter = moshi.adapter(AppBackupData::class.java)
        val restored = adapter.fromJson(adapter.toJson(kepsekBackup))
        assertNotNull(restored)
        assertTrue(restored!!.customFundSources.any { it.name == "Dana Taktis Kepsek" && it.isSecret })
    }
}
