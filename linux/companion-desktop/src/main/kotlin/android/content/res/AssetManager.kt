package android.content.res

import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import org.openmw.linux.Paths

/**
 * Desktop stand-in for android.content.res.AssetManager. The APK's assets hold OpenMW's resources
 * under `libopenmw/resources/`; on Linux those are the installed OpenMW resources folder.
 */
class AssetManager internal constructor() {
    fun open(fileName: String): InputStream {
        val rel = fileName.removePrefix("libopenmw/resources/")
        val f = File(Paths.openmwResources, rel)
        if (!f.isFile) throw FileNotFoundException("asset $fileName (looked for $f)")
        return f.inputStream()
    }
}
