package org.openmw.ui.controls

/**
 * On Android, the optional touch-controls layout that frames the companion on a single phone
 * screen. The Linux bottom screen never uses it.
 */
object TouchControls {
    val companionTouchLayout: Boolean get() = false
}
