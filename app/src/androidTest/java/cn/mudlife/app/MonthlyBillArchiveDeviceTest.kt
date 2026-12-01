package cn.mudlife.app

import android.content.Context
import android.content.ContextWrapper
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.mudlife.campuscard.Bill
import cn.mudlife.campuscard.BillArchiveStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.YearMonth

@RunWith(AndroidJUnit4::class)
class MonthlyBillArchiveDeviceTest {
    @Test fun migratesThenUpdatesOnlyOneEncryptedMonth() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(app.cacheDir, "monthly-archive-fixture")
        val ctx = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir() = sandbox
            override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences("monthly_fixture_$name", mode)
        }
        val legacy = EncryptedSharedPreferences.create(ctx, "school_bill_archive",
            MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
        val store = BillArchiveStore(ctx)
        try {
            store.clear()
            val start = YearMonth.of(2024, 1)
            val rows = org.json.JSONArray()
            repeat(24) {
                val month = start.plusMonths(it.toLong())
                rows.put(org.json.JSONObject().put("id", "row-$month").put("title", "private-fixture-title").put("time", "$month-01"))
            }
            val json = org.json.JSONObject().put("version", 1).put("owner", "fixture-owner").put("savedAt", 77).put("records", rows)
            check(legacy.edit().putString("fixture-owner", json.toString()).commit())
            assertEquals(24, store.read("fixture-owner")!!.records.size)
            assertFalse(legacy.contains("fixture-owner"))
            val dir = File(sandbox, "school_bill_months").listFiles()!!.single()
            fun parts() = dir.listFiles()!!.filter { it.isFile && it.name != "index" }.map { it.name }.toSet()
            val before = parts()
            val replacement = Bill("new", "private-fixture-title", "$start-02", 300L, "1", "", "", "", null)
            assertEquals(BillArchiveStore.WriteResult.SAVED, store.writeMonth("fixture-owner", start, listOf(replacement), 88))
            assertEquals(23, before.intersect(parts()).size)
            val latest = BillArchiveStore(ctx).read("fixture-owner")!!
            assertEquals(77L, latest.savedAt)
            assertEquals(88L, latest.months[start])
            assertEquals(replacement, latest.records.last())
            assertNull(store.read("other-owner"))
            assertFalse(dir.listFiles()!!.filter { it.isFile }.any {
                val raw = it.readBytes().toString(Charsets.ISO_8859_1)
                raw.contains("private-fixture-title") || raw.contains("fixture-owner")
            })
        } finally {
            store.clear()
        }
    }
}
