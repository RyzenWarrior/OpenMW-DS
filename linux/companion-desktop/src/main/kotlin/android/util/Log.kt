package android.util

/** Desktop stand-in for android.util.Log: lines go to stderr, prefixed like logcat. */
object Log {
    @Volatile var verbose: Boolean = System.getenv("OPENMW_DS_BOTTOM_DEBUG") == "1"

    private fun out(level: Char, tag: String?, msg: String?, tr: Throwable?): Int {
        val line = "$level/$tag: $msg"
        System.err.println(line)
        tr?.printStackTrace(System.err)
        return line.length
    }

    @JvmStatic fun v(tag: String?, msg: String?): Int = if (verbose) out('V', tag, msg, null) else 0
    @JvmStatic fun d(tag: String?, msg: String?): Int = if (verbose) out('D', tag, msg, null) else 0
    @JvmStatic fun d(tag: String?, msg: String?, tr: Throwable?): Int = if (verbose) out('D', tag, msg, tr) else 0
    @JvmStatic fun i(tag: String?, msg: String?): Int = out('I', tag, msg, null)
    @JvmStatic fun i(tag: String?, msg: String?, tr: Throwable?): Int = out('I', tag, msg, tr)
    @JvmStatic fun w(tag: String?, msg: String?): Int = out('W', tag, msg, null)
    @JvmStatic fun w(tag: String?, msg: String?, tr: Throwable?): Int = out('W', tag, msg, tr)
    @JvmStatic fun w(tag: String?, tr: Throwable?): Int = out('W', tag, "", tr)
    @JvmStatic fun e(tag: String?, msg: String?): Int = out('E', tag, msg, null)
    @JvmStatic fun e(tag: String?, msg: String?, tr: Throwable?): Int = out('E', tag, msg, tr)
}
