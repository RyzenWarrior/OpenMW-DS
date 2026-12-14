package android.os

/** Desktop stand-in for android.os.SystemClock. */
object SystemClock {
    @JvmStatic fun uptimeMillis(): Long = System.nanoTime() / 1_000_000L
    @JvmStatic fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000L
}
