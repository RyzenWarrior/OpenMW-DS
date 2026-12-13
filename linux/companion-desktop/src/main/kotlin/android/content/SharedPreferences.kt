package android.content

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject
import org.openmw.linux.Paths

/** Desktop stand-in for android.content.SharedPreferences (the parts the companion uses). */
interface SharedPreferences {
    fun getAll(): Map<String, *>
    fun getString(key: String, defValue: String?): String?
    fun getStringSet(key: String, defValues: Set<String>?): Set<String>?
    fun getInt(key: String, defValue: Int): Int
    fun getLong(key: String, defValue: Long): Long
    fun getFloat(key: String, defValue: Float): Float
    fun getBoolean(key: String, defValue: Boolean): Boolean
    fun contains(key: String): Boolean
    fun edit(): Editor

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putStringSet(key: String, values: Set<String>?): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putFloat(key: String, value: Float): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun commit(): Boolean
        fun apply()
    }
}

/**
 * One JSON file per preferences name under ~/.config/openmw-ds/prefs. Reads come from memory;
 * writes update memory at once and reach the disk on a background thread through a temp file and
 * a rename, so a crash never leaves a half-written file.
 */
internal class FileSharedPreferences private constructor(private val file: File) : SharedPreferences {
    private val lock = Any()
    private val values: MutableMap<String, Any> = load()

    private fun load(): MutableMap<String, Any> {
        val map = HashMap<String, Any>()
        runCatching {
            if (!file.isFile) return map
            val o = JSONObject(file.readText())
            for (k in o.keys()) {
                val entry = o.getJSONObject(k)
                val v: Any? = when (entry.getString("t")) {
                    "s" -> entry.getString("v")
                    "i" -> entry.getInt("v")
                    "l" -> entry.getLong("v")
                    "f" -> entry.getDouble("v").toFloat()
                    "b" -> entry.getBoolean("v")
                    "set" -> entry.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                    else -> null
                }
                if (v != null) map[k] = v
            }
        }.onFailure { android.util.Log.w("Prefs", "could not read $file; starting empty", it) }
        return map
    }

    private fun snapshotJson(): String = synchronized(lock) {
        val o = JSONObject()
        for ((k, v) in values) {
            val e = JSONObject()
            when (v) {
                is String -> { e.put("t", "s"); e.put("v", v) }
                is Int -> { e.put("t", "i"); e.put("v", v) }
                is Long -> { e.put("t", "l"); e.put("v", v) }
                is Float -> { e.put("t", "f"); e.put("v", v.toDouble()) }
                is Boolean -> { e.put("t", "b"); e.put("v", v) }
                is Set<*> -> { e.put("t", "set"); e.put("v", JSONArray(v.map { it.toString() })) }
                else -> continue
            }
            o.put(k, e)
        }
        o.toString(1)
    }

    private fun writeToDisk(): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".part")
        tmp.writeText(snapshotJson())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        true
    }.getOrElse {
        android.util.Log.e("Prefs", "could not write $file", it)
        false
    }

    override fun getAll(): Map<String, *> = synchronized(lock) { HashMap(values) }
    override fun getString(key: String, defValue: String?): String? =
        synchronized(lock) { values[key] as? String ?: defValue }
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
        synchronized(lock) { (values[key] as? Set<String>)?.toSet() ?: defValues }
    override fun getInt(key: String, defValue: Int): Int =
        synchronized(lock) { (values[key] as? Number)?.toInt() ?: defValue }
    override fun getLong(key: String, defValue: Long): Long =
        synchronized(lock) { (values[key] as? Number)?.toLong() ?: defValue }
    override fun getFloat(key: String, defValue: Float): Float =
        synchronized(lock) { (values[key] as? Number)?.toFloat() ?: defValue }
    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        synchronized(lock) { values[key] as? Boolean ?: defValue }
    override fun contains(key: String): Boolean = synchronized(lock) { values.containsKey(key) }

    override fun edit(): SharedPreferences.Editor = EditorImpl()

    private inner class EditorImpl : SharedPreferences.Editor {
        private val puts = LinkedHashMap<String, Any?>()
        private var clearAll = false

        override fun putString(key: String, value: String?) = chain { puts[key] = value }
        override fun putStringSet(key: String, values: Set<String>?) = chain { puts[key] = values?.toSet() }
        override fun putInt(key: String, value: Int) = chain { puts[key] = value }
        override fun putLong(key: String, value: Long) = chain { puts[key] = value }
        override fun putFloat(key: String, value: Float) = chain { puts[key] = value }
        override fun putBoolean(key: String, value: Boolean) = chain { puts[key] = value }
        override fun remove(key: String) = chain { puts[key] = null }
        override fun clear() = chain { clearAll = true }

        private fun merge() = synchronized(lock) {
            if (clearAll) values.clear()
            for ((k, v) in puts) if (v == null) values.remove(k) else values[k] = v
        }

        override fun commit(): Boolean {
            merge()
            return writeToDisk()
        }

        override fun apply() {
            merge()
            writer.execute { writeToDisk() }
        }

        private inline fun chain(block: () -> Unit): SharedPreferences.Editor {
            block()
            return this
        }
    }

    companion object {
        private val cache = ConcurrentHashMap<String, FileSharedPreferences>()
        private val writer = Executors.newSingleThreadExecutor { r ->
            Thread(r, "prefs-writer").apply { isDaemon = true }
        }

        fun open(name: String): FileSharedPreferences = cache.computeIfAbsent(name) {
            val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            FileSharedPreferences(File(Paths.prefsDir, "$safe.json"))
        }

        /** Waits for queued writes; called on exit. */
        fun flush() {
            runCatching { writer.submit {}.get() }
        }
    }
}
