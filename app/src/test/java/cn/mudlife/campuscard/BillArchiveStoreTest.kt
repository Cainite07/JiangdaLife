package cn.mudlife.campuscard

import java.io.File
import java.time.YearMonth
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [36])
class BillArchiveStoreTest {
    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("archive_fixture", 0)
    private fun store(write: (File, String) -> Unit = { f, s -> f.writeText(s) }) =
        BillArchiveStore(temp.root, { prefs }, { it.readText() }, write)

    private fun bill(month: YearMonth, title: String) = Bill("id-$month", title, "$month-01", 100L, "1", "", "", "", null)

    @Test fun refreshingOneMonthOnlyReplacesItsFileAndIndex() = runBlocking {
        val start = YearMonth.of(2024, 1)
        val bills = (0L until 24).map { bill(start.plusMonths(it), "original") }
        val archive = BillArchive(bills, 11L)
        val store = store()
        assertEquals(BillArchiveStore.WriteResult.SAVED, store.write("owner", archive))
        val dir = temp.root.listFiles()!!.single()
        fun shards() = dir.listFiles()!!.filter { it.isFile && it.name != "index" }.map { it.name }.toSet()
        val before = shards()
        val updated = bill(start, "updated")
        val writes = mutableListOf<String>()
        val counted = store { file, data -> writes += file.name; file.writeText(data) }
        assertEquals(BillArchiveStore.WriteResult.SAVED, counted.writeMonth("owner", start, listOf(updated), 22L))
        assertEquals(2, writes.size)
        assertEquals(23, before.intersect(shards()).size)
        val restored = requireNotNull(store().read("owner"))
        assertEquals(24, restored.records.size)
        assertEquals(updated, restored.records.last())
        assertEquals(11L, restored.savedAt)
        assertEquals(mapOf(start to 22L), restored.months)
        assertEquals(BillArchiveStore.WriteResult.SAVED, counted.writeMonth("owner", start, emptyList(), 33L))
        assertEquals(23, store().read("owner")!!.records.size)
        assertEquals(33L, store().read("owner")!!.months[start])
        assertNull(store().read("other"))
    }

    @Test fun selectedMonthAndComparisonArriveBeforeHistoryWithoutDuplicateReads() = runBlocking {
        val month = YearMonth.of(2026, 1)
        val rows = (0L..3L).map { bill(month.minusMonths(it), "bill") }
        val archive = BillArchive(rows, 11L, mapOf(month to 22L))
        assertEquals(BillArchiveStore.WriteResult.SAVED, store().write("owner", archive))
        val reads = mutableListOf<String>()
        val reader = BillArchiveStore(temp.root, { prefs }, { reads += it.name; it.readText() }, { _, _ -> error("unexpected write") })
        var preview: BillArchive? = null
        val full = reader.read("owner", month) {
            assertEquals(3, reads.size)
            preview = it
        }
        assertEquals(BillArchive(rows.take(2), 0L, mapOf(month to 22L, month.minusMonths(1) to 11L)), preview)
        assertEquals(archive, full)
        assertEquals(5, reads.size)
        assertEquals(5, reads.distinct().size)
    }

    @Test fun historyCanExceedOldLimitAcrossMonthsAndOwnersStaySeparate() = runBlocking {
        val month = YearMonth.of(2026, 10)
        val rows = listOf(month.plusMonths(1), month).map { bill(it, "a").copy(description = "x".repeat(3_050_000)) }
        val store = store()
        assertEquals(BillArchiveStore.WriteResult.SAVED, store.write("a", BillArchive(rows, 9L)))
        assertEquals(BillArchiveStore.WriteResult.SAVED, store.writeMonth("b", month, listOf(bill(month, "b")), 8L))
        assertEquals(rows, store.read("a")!!.records)
        assertEquals("b", store.read("b")!!.records.single().title)
    }

    @Test fun interruptedMigrationKeepsLegacyDataAndCanResume() = runBlocking {
        val raw = """{"version":2,"owner":"owner","savedAt":42,"months":{"2026-10":11},"records":[{"id":"id","title":"old","time":"2026-10-01"}]}"""
        prefs.edit().putString("owner", raw).commit()
        val failing = store { file, data ->
            if (file.name == "index") throw java.io.IOException("fixture")
            file.writeText(data)
        }
        assertEquals("old", failing.read("owner")!!.records.single().title)
        assertEquals(raw, prefs.getString("owner", null))
        assertEquals(42L, store().read("owner")!!.savedAt)
        assertFalse(prefs.contains("owner"))
        assertEquals(11L, store().read("owner")!!.months[YearMonth.of(2026, 10)])
    }

    @Test fun rejectedWritesKeepPreviousSnapshotReadableAndAllowRetry() = runBlocking {
        val month = YearMonth.of(2026, 11)
        val old = BillArchive(emptyList(), 11L)
        val store = store()
        assertEquals(BillArchiveStore.WriteResult.SAVED, store.write("owner", old))
        val row = bill(month, "test")
        val huge = listOf(row.copy(description = "x".repeat(6_000_000)))
        assertEquals(BillArchiveStore.WriteResult.TOO_LARGE, store.writeMonth("owner", month, huge, 22L))
        assertEquals(old, store().read("owner"))
        val failing = store { file, data ->
            if (file.name == "index") throw java.io.IOException("fixture")
            file.writeText(data)
        }
        assertEquals(BillArchiveStore.WriteResult.FAILED, failing.writeMonth("owner", month, listOf(row), 22L))
        assertEquals(old, store().read("owner"))
        assertEquals(BillArchiveStore.WriteResult.SAVED, store.writeMonth("owner", month, listOf(row), 22L))
        assertEquals(listOf(row), store().read("owner")!!.records)
    }
}
