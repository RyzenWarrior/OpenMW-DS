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

        val adapter = object : MouseAdapter() {
            private var down = false
            private val id = PointerId(1)

            private fun send(e: MouseEvent, type: PointerEventType, pressed: Boolean) {
                val scale = component.graphicsConfiguration?.defaultTransform?.scaleX ?: 1.0
                val pos = Offset((e.x * scale).toFloat(), (e.y * scale).toFloat())
                runCatching {
                    scene.sendPointerEvent(
                        eventType = type,
                        pointers = listOf(ComposeScenePointer(id, pos, pressed, PointerType.Touch)),
                        buttons = PointerButtons(isPrimaryPressed = pressed),
                        timeMillis = e.`when`,
                        nativeEvent = e,
                    )
                }.onFailure { Log.e(TAG, "touch event failed", it) }
            }

            override fun mousePressed(e: MouseEvent) {
                if (helperActive) return // fingers come from openmw-ds-touch instead
                if (e.button != MouseEvent.BUTTON1 || down) return
                down = true
                send(e, PointerEventType.Press, true)
            }

            override fun mouseDragged(e: MouseEvent) {
                if (down) send(e, PointerEventType.Move, true)
            }

            override fun mouseReleased(e: MouseEvent) {
                if (e.button != MouseEvent.BUTTON1 || !down) return
                down = false
                send(e, PointerEventType.Release, false)
            }
        }
        component.addMouseListener(adapter)
        component.addMouseMotionListener(adapter)
        Log.i(TAG, "presses on the bottom screen are sent as touch")
        if (System.getenv("OPENMW_DS_BOTTOM_MULTITOUCH") != "0") startHelper(component, scene, window.title)
        return true
    }

    @Volatile private var helperActive = false

    /**
     * Real multi-touch (pinch, two-finger gestures) through openmw-ds-touch, which reads the
     * touchscreen through XInput 2.2. Without a touchscreen, or if it cannot get the window's
     * touches, it says "notouch" and the single-finger mouse path above stays in charge.
     */
    private fun startHelper(component: Component, scene: ComposeScene, title: String) {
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
            val fingers = LinkedHashMap<Int, Offset>()
            proc.inputStream.bufferedReader().forEachLine { line ->
                val parts = line.trim().split(' ')
                when (parts[0]) {
                    "ready" -> {
                        helperActive = true
                        Log.i(TAG, "multi-touch on (openmw-ds-touch)")
                    }
                    "notouch" -> Log.i(TAG, "no multi-touch here; single-finger touch")
                    "b", "u", "e" -> if (parts.size >= 4) {
                        val id = parts[1].toIntOrNull() ?: return@forEachLine
                        val scale = component.graphicsConfiguration?.defaultTransform?.scaleX ?: 1.0
                        val pos = Offset(
                            ((parts[2].toFloatOrNull() ?: 0f) * scale).toFloat(),
                            ((parts[3].toFloatOrNull() ?: 0f) * scale).toFloat(),
                        )
                        val type = when (parts[0]) {
                            "b" -> PointerEventType.Press
                            "u" -> PointerEventType.Move
                            else -> PointerEventType.Release
                        }
                        val pointers: List<ComposeScenePointer>
                        synchronized(fingers) {
                            fingers[id] = pos
                            pointers = fingers.map { (fid, p) ->
                                ComposeScenePointer(PointerId(1000L + fid), p, !(parts[0] == "e" && fid == id), PointerType.Touch)
                            }
                            if (parts[0] == "e") fingers.remove(id)
                        }
                        val anyDown = pointers.any { it.pressed }
                        javax.swing.SwingUtilities.invokeLater {
                            runCatching {
                                scene.sendPointerEvent(
                                    eventType = type,
                                    pointers = pointers,
                                    buttons = PointerButtons(isPrimaryPressed = anyDown),
                                )
                            }.onFailure { Log.e(TAG, "touch event failed", it) }
                        }
                    }
                }
            }
            helperActive = false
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
