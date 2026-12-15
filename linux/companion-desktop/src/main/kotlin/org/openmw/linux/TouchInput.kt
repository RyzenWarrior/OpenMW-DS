package org.openmw.linux

import android.util.Log
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.scene.ComposeScenePointer
import java.awt.Component
import java.awt.Container
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseListener
import java.awt.event.MouseMotionListener
import java.util.IdentityHashMap

/**
 * Makes presses on the window reach Compose as TOUCH, not mouse.
 *
 * The companion is a touch UI written for Android, where dragging a list scrolls it. Compose for
 * Desktop sends every AWT mouse event as PointerType.Mouse, and its scrollables deliberately
 * ignore mouse drags (desktop lists scroll with the wheel). On the Thor a finger arrives in Java as
 * a mouse, so without this no list, pager or grid could be scrolled with a finger.
 *
 * Compose has no public switch for this, so this takes Compose's own mouse listener off the
 * window's canvas and feeds the same presses, drags and releases to the scene as one touch pointer
 * (the wheel stays with Compose). It reaches the scene by reflection, which is tied to the Compose
 * version pinned in build.gradle.kts; if it cannot find what it needs it changes nothing and logs
 * why, so the window still works as a plain mouse window.
 */
@OptIn(InternalComposeUiApi::class)
object TouchInput {
    private const val TAG = "TouchInput"
    private const val MEDIATOR = "androidx.compose.ui.scene.ComposeSceneMediator"

    fun install(window: ComposeWindow): Boolean {
        val scene = findScene(window)
        if (scene == null) {
            Log.w(TAG, "Compose scene not found; touch stays mouse (lists scroll with the wheel only)")
            return false
        }
        val target = findCanvas(window.contentPane)
        if (target == null) {
            Log.w(TAG, "Compose canvas not found; touch stays mouse")
            return false
        }
        val (component, composeListener) = target
        component.removeMouseListener(composeListener)
        (composeListener as? MouseMotionListener)?.let { component.removeMouseMotionListener(it) }

        val router = Router(component, scene)
        component.addMouseListener(router)
        component.addMouseMotionListener(router)
        Log.i(TAG, "presses on the bottom screen are sent as touch")
        if (System.getenv("OPENMW_DS_BOTTOM_MULTITOUCH") != "0") startHelper(router, window.title)
        return true
    }

    /**
     * Turns presses (from the mouse path, or fingers from openmw-ds-touch) into touch pointers for
     * the scene. Everything here runs on the AWT event thread.
     *
     * It is written so touch cannot get stuck, which it did on the Thor now and then:
     *  - a finger whose "up" never arrived stays pressed in Compose, and every later tap then
     *    looks like a second finger, so nothing clicks. Fingers silent for [STALE_MS] are
     *    released, and so is anything still down when a new single press starts;
     *  - when openmw-ds-touch is in charge the mouse path is ignored, so if the X server stops
     *    giving it the touches (it can lose them when the window is re-created or re-raised),
     *    nothing would answer. A mouse press with no finger from the helper within [HELPER_WAIT_MS]
     *    means exactly that: from then on the mouse path is used, and it is logged.
     */
    private class Router(private val component: Component, private val scene: ComposeScene) : MouseAdapter() {
        private class Finger(var pos: Offset, var lastMs: Long)

        private val fingers = LinkedHashMap<Int, Finger>()
        private var mouseDown = false
        private var mousePos = Offset.Zero
        private var lastHelperBeginMs = 0L
        private var pendingPress: MouseEvent? = null
        @Volatile var helperInCharge = false

        private val watchdog = javax.swing.Timer(500) { releaseStale(System.currentTimeMillis()) }.apply { start() }

        private fun scaled(x: Number, y: Number): Offset {
            val scale = component.graphicsConfiguration?.defaultTransform?.scaleX ?: 1.0
            return Offset((x.toDouble() * scale).toFloat(), (y.toDouble() * scale).toFloat())
        }

        private fun send(type: PointerEventType, pointers: List<ComposeScenePointer>, native: Any? = null) {
            runCatching {
                scene.sendPointerEvent(
                    eventType = type,
                    pointers = pointers,
                    buttons = PointerButtons(isPrimaryPressed = pointers.any { it.pressed }),
                    nativeEvent = native,
                )
            }.onFailure { Log.e(TAG, "touch event failed", it) }
        }

        private fun fingerPointers(upId: Int? = null) = fingers.map { (id, f) ->
            ComposeScenePointer(PointerId(1000L + id), f.pos, id != upId, PointerType.Touch)
        }

        private fun mousePointer(pressed: Boolean) =
            listOf(ComposeScenePointer(PointerId(1), mousePos, pressed, PointerType.Touch))

        private fun releaseFinger(id: Int, why: String?) {
            if (!fingers.containsKey(id)) return
            if (why != null) Log.w(TAG, "released finger $id: $why")
            send(PointerEventType.Release, fingerPointers(upId = id))
            fingers.remove(id)
        }

        private fun releaseStale(now: Long) {
            for (id in fingers.filter { now - it.value.lastMs > STALE_MS }.keys.toList())
                releaseFinger(id, "no news for ${STALE_MS / 1000} s (its lift was lost)")
        }

        private fun releaseEverything(why: String) {
            for (id in fingers.keys.toList()) releaseFinger(id, why)
            if (mouseDown) {
                Log.w(TAG, "released the press: $why")
                mouseDown = false
                send(PointerEventType.Release, mousePointer(false))
            }
        }

        // ---- fingers from openmw-ds-touch -----------------------------------------------------

        fun helperReady() {
            helperInCharge = true
            Log.i(TAG, "multi-touch on (openmw-ds-touch)")
        }

        fun helperEvent(kind: String, id: Int, x: Float, y: Float) {
            if (!helperInCharge) return // gave up on it; the mouse path answers
            val now = System.currentTimeMillis()
            val pos = scaled(x, y)
            when (kind) {
                "b" -> {
                    lastHelperBeginMs = now
                    pendingPress = null // the same touch, seen by the helper: not a mouse press
                    // A new touch with nothing else moving: whatever is still "down" is left over.
                    releaseStale(now)
                    if (fingers.isNotEmpty() && fingers.values.all { now - it.lastMs > 600 })
                        for (old in fingers.keys.toList()) releaseFinger(old, "a new touch began while it sat still")
                    if (mouseDown) releaseEverything("a finger began during a mouse press")
                    fingers[id] = Finger(pos, now)
                    send(PointerEventType.Press, fingerPointers())
                }
                "u" -> fingers[id]?.let {
                    it.pos = pos
                    it.lastMs = now
                    send(PointerEventType.Move, fingerPointers())
                }
                "e" -> fingers[id]?.let {
                    it.pos = pos
                    releaseFinger(id, null)
                }
            }
        }

        fun helperGone() {
            if (helperInCharge) Log.w(TAG, "openmw-ds-touch stopped; single-finger touch")
            helperInCharge = false
            releaseEverything("the touch helper stopped")
        }

        // ---- the mouse path (single finger) ---------------------------------------------------

        override fun mousePressed(e: MouseEvent) {
            if (e.button != MouseEvent.BUTTON1) return
            if (helperInCharge) {
                if (System.currentTimeMillis() - lastHelperBeginMs < HELPER_WAIT_MS) return
                // Wait briefly: the helper's copy of this touch may still be on its way.
                pendingPress = e
                javax.swing.Timer(HELPER_WAIT_MS.toInt()) {
                    val p = pendingPress ?: return@Timer
                    pendingPress = null
                    Log.w(TAG, "openmw-ds-touch is not receiving touches any more; using single-finger touch")
                    helperInCharge = false
                    releaseEverything("switching to single-finger touch")
                    press(p)
                }.apply { isRepeats = false; start() }
                return
            }
            press(e)
        }

        private fun press(e: MouseEvent) {
            if (mouseDown) releaseEverything("a new press began before the last one ended")
            mouseDown = true
            mousePos = scaled(e.x, e.y)
            send(PointerEventType.Press, mousePointer(true), e)
        }

        override fun mouseDragged(e: MouseEvent) {
            if (!mouseDown) return
            mousePos = scaled(e.x, e.y)
            send(PointerEventType.Move, mousePointer(true), e)
        }

        override fun mouseReleased(e: MouseEvent) {
            if (e.button != MouseEvent.BUTTON1) return
            if (pendingPress != null) {
                // Released before we decided: it was a quick tap the helper never saw.
                val p = pendingPress!!
                pendingPress = null
                Log.w(TAG, "openmw-ds-touch is not receiving touches any more; using single-finger touch")
                helperInCharge = false
                press(p)
            }
            if (!mouseDown) return
            mouseDown = false
            mousePos = scaled(e.x, e.y)
            send(PointerEventType.Release, mousePointer(false), e)
        }

        companion object {
            const val STALE_MS = 4000L
            const val HELPER_WAIT_MS = 150L
        }
    }

    /**
     * Real multi-touch (pinch, two-finger gestures) through openmw-ds-touch, which reads the
     * touchscreen through XInput 2.2. Without a touchscreen, or if it cannot get the window's
     * touches, it says "notouch" and the single-finger mouse path stays in charge.
     */
    private fun startHelper(router: Router, title: String) {
        val exe = System.getenv("OPENMW_DS_TOUCH")?.let { java.io.File(it) }
            ?: java.io.File(java.io.File(System.getenv("OPENMW_DS_CLAIM") ?: "/usr/bin/openmw-ds-claim").parentFile, "openmw-ds-touch")
        if (!exe.canExecute()) {
            Log.i(TAG, "no openmw-ds-touch; single-finger touch only")
            return
        }
        val proc = runCatching {
            ProcessBuilder(exe.path, title).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        }.getOrElse {
            Log.w(TAG, "cannot start openmw-ds-touch: ${it.message}")
            return
        }
        Thread({
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    val parts = line.trim().split(' ')
                    when (parts[0]) {
                        "ready" -> javax.swing.SwingUtilities.invokeLater { router.helperReady() }
                        "notouch" -> Log.i(TAG, "no multi-touch here; single-finger touch")
                        "b", "u", "e" -> if (parts.size >= 4) {
                            val id = parts[1].toIntOrNull() ?: return@forEachLine
                            val x = parts[2].toFloatOrNull() ?: return@forEachLine
                            val y = parts[3].toFloatOrNull() ?: return@forEachLine
                            javax.swing.SwingUtilities.invokeLater { router.helperEvent(parts[0], id, x, y) }
                        }
                    }
                }
            }
            javax.swing.SwingUtilities.invokeLater { router.helperGone() }
        }, "touch-helper").apply { isDaemon = true }.start()
    }

    /** The AWT component Compose listens on, and Compose's listener there. */
    private fun findCanvas(root: Component): Pair<Component, MouseListener>? {
        root.mouseListeners.firstOrNull { it.javaClass.name.startsWith(MEDIATOR) }?.let { return root to it }
        if (root is Container) for (child in root.components) findCanvas(child)?.let { return it }
        return null
    }

    /** Breadth-first through Compose's own objects behind the window, to the ComposeScene. */
    private fun findScene(window: ComposeWindow): ComposeScene? {
        val seen = IdentityHashMap<Any, Boolean>()
        var level = listOf<Any>(window)
        repeat(7) {
            val next = ArrayList<Any>()
            for (obj in level) {
                if (seen.put(obj, true) != null) continue
                if (obj is ComposeScene) return obj
                var c: Class<*>? = obj.javaClass
                while (c != null && !c.name.startsWith("java.") && !c.name.startsWith("javax.")) {
                    for (f in c.declaredFields) {
                        if (java.lang.reflect.Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                        val v = runCatching { f.isAccessible = true; f.get(obj) }.getOrNull() ?: continue
                        val n = v.javaClass.name
                        if (v is ComposeScene) return v
                        if (n.startsWith("androidx.compose.ui.") || n.startsWith("kotlin.Lazy") ||
                            n.startsWith("kotlin.SynchronizedLazyImpl") || n.startsWith("kotlin.UnsafeLazyImpl")
                        ) next += v
                    }
                    c = c.superclass
                }
            }
            level = next
        }
        return null
    }
}
