package org.openmw

/** The Android drawables the companion uses, copied from app/src/main/res at build time. */
object R {
    object drawable {
        const val openmw_ds_splash = 1
        const val apps_24dp = 2
        const val keyboard_24dp_e8eaed_fill0_wght400_grad0_opsz24 = 3

        fun path(id: Int): String = when (id) {
            openmw_ds_splash -> "drawable/openmw_ds_splash.png"
            apps_24dp -> "drawable/apps_24dp.xml"
            keyboard_24dp_e8eaed_fill0_wght400_grad0_opsz24 -> "drawable/keyboard_24dp_e8eaed_fill0_wght400_grad0_opsz24.xml"
            else -> error("unknown drawable id $id")
        }
    }
}
