package android.content

import java.io.File
import org.openmw.linux.Paths

/**
 * Desktop stand-in for android.content.Context. The companion only uses it for
 * [getSharedPreferences], [cacheDir] and [applicationContext], so this is one process-wide object.
 */
open class Context internal constructor() {
    open val applicationContext: Context get() = this

    open val cacheDir: File get() = Paths.cacheDir.also { it.mkdirs() }

    val assets: android.content.res.AssetManager = android.content.res.AssetManager()

    open fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        FileSharedPreferences.open(name)

    companion object {
        const val MODE_PRIVATE = 0

        /** The one context of this process. */
        val app: Context = Context()
    }
}
