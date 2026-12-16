package cn.mudlife.campuscard

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import androidx.security.crypto.EncryptedFile
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.time.YearMonth

data class BillArchive(val records: List<Bill>, val savedAt: Long, val months: Map<YearMonth, Long> = emptyMap())

/** Each account has an encrypted index and separately encrypted, immutable month files. */
class BillArchiveStore internal constructor(
    private val root: File,
    private val legacy: () -> SharedPreferences,
    private val readFile: (File) -> String,
    private val writeFile: (File, String) -> Unit
) {
    private constructor(files: BillArchiveFiles) : this(files.root, files::legacy, files::read, files::write)
    constructor(context: Context) : this(BillArchiveFiles(context.applicationContext))

    enum class WriteResult(val warning: String?) {
        SAVED(null),
        TOO_LARGE("学校账单已加载，单月份记录超过本机缓存上限，本次更新未保存"),
        FAILED("学校账单已加载，本次更新未保存到本机，可下拉刷新重试")
    }

    private class MonthTooLarge : Exception()
    private data class Index(val savedAt: Long, val times: Map<YearMonth, Long>, val parts: Map<String, String>)
    private companion object {
        val lock = Mutex()
        const val INDEX = "index"
    }

    private fun directory(owner: String): File {
        require(owner.isNotBlank())
        val name = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(root, name)
    }

    private fun monthTimes(json: JSONObject?): Map<YearMonth, Long> = json?.let { obj ->
        obj.keys().asSequence().mapNotNull { key ->
            runCatching { YearMonth.parse(key) to obj.getLong(key) }.getOrNull()
        }.toMap()
    }.orEmpty()

    private fun records(array: JSONArray): List<Bill> = array.objects().map { b ->
        Bill(b.clean("id"), b.clean("title"), b.clean("time"), b.longOrNull("fen"), b.clean("type"), b.clean("typeName"),
            b.clean("merchant"), b.clean("payment"), b.longOrNull("balance"), b.clean("direction"), b.clean("description"))
    }

    private fun index(dir: File, owner: String): Index? {
        val file = File(dir, INDEX)
        if (!file.exists()) return null
        val json = JSONObject(readFile(file))
        require(json.getInt("version") == 1 && json.getString("owner") == owner)
        val parts = json.getJSONObject("parts")
        return Index(json.getLong("savedAt"), monthTimes(json.getJSONObject("months")),
            parts.keys().asSequence().associateWith { UUID.fromString(parts.getString(it)).toString() })
    }

    private fun oldArchive(owner: String): BillArchive? {
        val raw = legacy().getString(owner, null) ?: return null
        val json = JSONObject(raw)
        require(json.getInt("version") in 1..2 && json.getString("owner") == owner)
        return BillArchive(records(json.getJSONArray("records")), json.getLong("savedAt"), monthTimes(json.optJSONObject("months")))
    }

    private suspend fun <T> access(block: suspend () -> T): T =
        lock.withLock { withContext(Dispatchers.IO) { block() } }

    suspend fun read(
        owner: String, firstMonth: YearMonth? = null, onFirstMonths: suspend (BillArchive) -> Unit = {}
    ): BillArchive? = access {
        val dir = directory(owner)
        val current = index(dir, owner)
        if (current == null) {
            val old = oldArchive(owner) ?: return@access null
            // A failed migration must still let the user open the original cache.
            attempt(dir, owner) { replace(dir, owner, old) }
            return@access old
        }
        // Publish the selected month and its comparison month without decoding either file twice.
        val pending = current.parts.toMutableMap()
        fun readPart(id: String) = records(JSONArray(readFile(File(dir, id))))
        val rows = mutableListOf<Bill>()
        if (firstMonth != null) {
            val times = mutableMapOf<YearMonth, Long>()
            for (month in listOf(firstMonth, firstMonth.minusMonths(1))) {
                pending.remove(month.toString())?.let { rows += readPart(it) }
                val saved = current.times[month] ?: current.savedAt
                if (saved > 0) times[month] = saved
            }
            // The rest of the history is still unknown, even for a complete archive.
            if (pending.isNotEmpty() && firstMonth in times) {
                onFirstMonths(BillArchive(rows.sortedByDescending { it.time }, 0L, times))
            }
        }
        for (id in pending.values) rows += readPart(id)
        collectUnused(dir, current)
        BillArchive(rows.sortedByDescending { it.time }, current.savedAt, current.times)
    }

    suspend fun write(owner: String, archive: BillArchive): WriteResult = access {
        val dir = directory(owner)
        attempt(dir, owner) { replace(dir, owner, archive) }
    }

    suspend fun writeMonth(owner: String, month: YearMonth, fresh: List<Bill>, savedAt: Long): WriteResult = access {
        val dir = directory(owner)
        attempt(dir, owner) {
            val key = month.toString()
            require(fresh.all { it.time.startsWith(key) })
            val previous = index(dir, owner) ?: oldArchive(owner)?.let { replace(dir, owner, it) }
                ?: Index(0, emptyMap(), emptyMap())
            val parts = previous.parts.toMutableMap()
            if (fresh.isEmpty()) parts.remove(key) else parts[key] = savePart(dir, fresh)
            publish(dir, owner, Index(previous.savedAt, previous.times + (month to savedAt), parts))
        }
    }

    private fun replace(dir: File, owner: String, archive: BillArchive): Index {
        val parts = archive.records.groupBy { it.time.take(7) }.mapValues { (_, rows) -> savePart(dir, rows) }
        val next = Index(archive.savedAt, archive.months, parts)
        publish(dir, owner, next)
        // Ownership changes only after the complete replacement is visible.
        runCatching { if (legacy().contains(owner)) legacy().edit().remove(owner).commit() }
        return next
    }

    private fun savePart(dir: File, rows: List<Bill>): String {
        val data = JSONArray()
        for (b in rows) data.put(JSONObject().put("id", b.id).put("title", b.title).put("time", b.time)
            .put("fen", b.fen ?: JSONObject.NULL).put("type", b.type).put("typeName", b.typeName)
            .put("merchant", b.merchant).put("payment", b.payment).put("balance", b.balance ?: JSONObject.NULL)
            .put("direction", b.direction).put("description", b.description))
        val value = data.toString()
        if (value.length > 6_000_000) throw MonthTooLarge()
        check(dir.isDirectory || dir.mkdirs())
        val name = UUID.randomUUID().toString()
        writeFile(File(dir, name), value)
        return name
    }

    private fun publish(dir: File, owner: String, next: Index) {
        // EncryptedFile authenticates the basename. Stage "index" on the same filesystem under the same name.
        val stage = File(dir, "stage")
        check(stage.isDirectory || stage.mkdirs())
        val pending = File(stage, INDEX)
        if (pending.exists()) check(pending.delete())
        val times = JSONObject().apply { next.times.forEach { (month, time) -> put(month.toString(), time) } }
        val json = JSONObject().put("version", 1).put("owner", owner).put("savedAt", next.savedAt)
            .put("months", times).put("parts", JSONObject(next.parts))
        writeFile(pending, json.toString())
        Files.move(pending.toPath(), File(dir, INDEX).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        collectUnused(dir, next)
    }

    private fun collectUnused(dir: File, current: Index) {
        val keep = current.parts.values.toSet()
        dir.listFiles()?.forEach { if (it.isFile && it.name != INDEX && it.name !in keep) it.delete() }
    }

    private inline fun attempt(dir: File, owner: String, block: () -> Unit): WriteResult = try {
        block()
        WriteResult.SAVED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // A partial write never supersedes the index. Remove only unreferenced private shards.
        runCatching {
            collectUnused(dir, index(dir, owner) ?: Index(0, emptyMap(), emptyMap()))
            File(File(dir, "stage"), INDEX).delete()
        }
        if (error is MonthTooLarge) WriteResult.TOO_LARGE else WriteResult.FAILED
    }

    suspend fun clear() = access {
        try {
            runCatching { legacy().edit().clear().commit() }
        } finally {
            if (root.exists()) root.deleteRecursively()
        }
        Unit
    }
}

private class BillArchiveFiles(private val app: Context) {
    val root = File(app.noBackupFilesDir, "school_bill_months")
    private val master by lazy { MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build() }
    private val prefs by lazy {
        EncryptedSharedPreferences.create(app, "school_bill_archive", master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    }
    fun legacy(): SharedPreferences = prefs
    private fun encrypted(file: File) = EncryptedFile.Builder(app, file, master,
        EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB).build()
    fun read(file: File): String = encrypted(file).openFileInput().bufferedReader().use { it.readText() }
    fun write(file: File, value: String) {
        encrypted(file).openFileOutput().use { it.write(value.toByteArray(Charsets.UTF_8)) }
        RandomAccessFile(file, "rw").use { it.fd.sync() }
    }
}

object BillLedger {
    fun direction(bill: Bill): String = bill.direction.takeIf { it == "1" || it == "2" }
        ?: when (BillPolicy.prefix(bill.type)) { "+" -> "1"; "−" -> "2"; else -> "" }
    fun months(records: List<Bill>): List<YearMonth> = (listOf(YearMonth.now()) +
        records.asSequence().map { it.time.take(7) }.distinct().mapNotNull { runCatching { YearMonth.parse(it) }.getOrNull() }
    ).distinct().sortedDescending()
    fun key(bill: Bill) = listOf(bill.id, bill.time, bill.fen, bill.type, bill.direction, bill.merchant).joinToString("|")
}
