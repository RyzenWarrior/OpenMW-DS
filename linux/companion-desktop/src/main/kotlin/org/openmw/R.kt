package org.openmw

/** The two Android drawables the companion uses, copied from app/src/main/res at build time. */
object R {
    object drawable {
        const val openmw_ds_splash = 1
        const val apps_24dp = 2

        fun path(id: Int): String = when (id) {
            openmw_ds_splash -> "drawable/openmw_ds_splash.png"
            apps_24dp -> "drawable/apps_24dp.xml"
            else -> error("unknown drawable id $id")
        }
    }
}
