package org.openmw.linux

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SocketChannel
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The bottom screen's end of the game connection (linux/PROTOCOL.md). One background thread keeps
 * (re)connecting and reads frames; game callbacks ('C') are handed to [GameCallbacks] on that
 * thread, the way Android's engine thread calls into Kotlin. Calls into the game ('N') may come
 * from any thread.
 */
object GameLink {
    const val PROTOCOL = 1
    private const val TAG = "GameLink"
    private const val MAX_FRAME = 64 * 1024 * 1024

    enum class Status { WAITING, REPLAYING, LIVE, INCOMPATIBLE }

    private val _status = MutableStateFlow(Status.WAITING)
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Set once a connection has ever reached [Status.LIVE]; used for "exit with the game". */
    @Volatile var everConnected = false
        private set

    /** Called when an established connection ends. */
    @Volatile var onDisconnected: (() -> Unit)? = null

    @Volatile private var channel: SocketChannel? = null
    private val writeLock = Any()
    private val natives = ConcurrentHashMap<String, String>()
    private val pending = ConcurrentHashMap<Int, CompletableFuture<Result>>()
    private val nextId = AtomicInteger(1)
    private val warned = ConcurrentHashMap.newKeySet<String>()

    class Result(val type: String, val int: Int = 0, val str: String? = null,
                 val ints: IntArray? = null, val floats: FloatArray? = null)

    fun socketPath(): File {
        System.getenv("OPENMW_DS_SOCKET")?.takeIf { it.isNotBlank() }?.let { return File(it) }
        System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() }?.let { return File(it, "openmw-ds.sock") }
        val uid = runCatching {
            java.nio.file.Files.getAttribute(File(System.getProperty("user.home")).toPath(), "unix:uid") as Int
        }.getOrDefault(0)
        return File("/tmp/openmw-ds-$uid.sock")
    }

    fun start() {
        Thread(::runLoop, "game-link").apply { isDaemon = true }.start()
    }

    private fun runLoop() {
        val path = socketPath()
        Log.i(TAG, "waiting for the game on $path")
        while (true) {
            val ch = try {
                SocketChannel.open(StandardProtocolFamily.UNIX).also {
                    it.connect(UnixDomainSocketAddress.of(path.toPath()))
                }
            } catch (_: Exception) {
                    Thread.sleep(400)
                continue
            }
            channel = ch
            _status.value = Status.REPLAYING
            Log.i(TAG, "connected to the game")
            try {
                send('H', Writer().u32(PROTOCOL).str("openmw-ds-bottom").bytes())
                readLoop(ch)
            } catch (e: EOFException) {
                Log.i(TAG, "the game closed the connection")
            } catch (e: Exception) {
                Log.w(TAG, "connection lost: ${e.message}")
            } finally {
                channel = null
                runCatching { ch.close() }
                pending.values.forEach { it.complete(Result("V")) }
                pending.clear()
                natives.clear()
                val wasLive = _status.value == Status.LIVE
                if (_status.value != Status.INCOMPATIBLE) _status.value = Status.WAITING
                if (wasLive || everConnected) onDisconnected?.invoke()
            }
            Thread.sleep(400)
        }
    }

    private fun readFully(ch: SocketChannel, buf: ByteBuffer) {
        while (buf.hasRemaining()) if (ch.read(buf) < 0) throw EOFException()
    }

    private fun readLoop(ch: SocketChannel) {
        val head = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        while (true) {
            head.clear()
            readFully(ch, head)
            head.flip()
            val len = head.int
            if (len < 1 || len > MAX_FRAME) throw IllegalStateException("bad frame length $len")
            val body = ByteBuffer.allocate(len).order(ByteOrder.LITTLE_ENDIAN)
            readFully(ch, body)
            body.flip()
            val type = (body.get().toInt() and 0xFF).toChar()
            onFrame(type, Reader(body))
        }
    }

    private fun onFrame(type: Char, r: Reader) {
        when (type) {
            'H' -> {
                val proto = r.u32()
                val name = r.str()
                val n = r.u32()
                repeat(n) { natives[r.str()] = r.str() }
                if (proto != PROTOCOL || name != "openmw-ds-linux") {
                    Log.e(TAG, "the game speaks protocol $proto ($name); this bottom screen speaks $PROTOCOL")
                    _status.value = Status.INCOMPATIBLE
                    throw IllegalStateException("incompatible game")
                }
                Log.i(TAG, "game ready: protocol $proto, ${natives.size} native functions")
                Health.mark("linked")
            }
            'C' -> {
                val method = r.str()
                val sig = r.str()
                val args = decodeArgs(sig, r)
                try {
                    GameCallbacks.dispatch(method, args)
                } catch (t: Throwable) {
                    Log.e(TAG, "callback $method failed", t)
                }
            }
            'E' -> {
                _status.value = Status.LIVE
                everConnected = true
                Log.i(TAG, "replay done; live")
                Health.mark("live")
            }
            'R' -> {
                val id = r.u32()
                val ok = r.u8() != 0
                val t = r.str()
                val res = when (t) {
                    "Z", "I" -> Result(t, int = r.i32())
                    "S" -> Result(t, str = r.str())
                    "[I" -> Result(t, ints = IntArray(r.u32()) { r.i32() })
                    "[F" -> Result(t, floats = FloatArray(r.u32()) { r.f32() })
                    else -> Result(t)
                }
                pending.remove(id)?.complete(if (ok) res else Result("V"))
            }
            'W' -> {
                val path = r.str()
                val w = r.u32()
                val h = r.u32()
                val header = r.u32()
                TopScreen.onSurface(path, w, h, header)
            }
            't' -> {
                val action = r.u8()
                val x = r.f32()
                val y = r.f32()
                TopScreen.onTouch(action, x, y)
            }
            else -> Unit // unknown frames are ignored, as the protocol says
        }
    }

    /** JNI signature → values, in order: I Int, F Float, Z Boolean, String, ByteArray, IntArray, FloatArray. */
    private fun decodeArgs(sig: String, r: Reader): List<Any?> {
        val out = ArrayList<Any?>()
        var i = sig.indexOf('(') + 1
        while (i < sig.length && sig[i] != ')') {
            when (sig[i]) {
                'I' -> out += r.i32()
                'F' -> out += r.f32()
                'Z' -> out += (r.u8() != 0)
                'L' -> {
                    val end = sig.indexOf(';', i)
                    out += r.str()
                    i = end
                }
                '[' -> {
                    i++
                    when (sig[i]) {
                        'B' -> out += r.bytes()
                        'I' -> out += IntArray(r.u32()) { r.i32() }
                        'F' -> out += FloatArray(r.u32()) { r.f32() }
                        else -> throw IllegalStateException("unsupported array in $sig")
                    }
                }
                else -> throw IllegalStateException("unsupported signature $sig")
            }
            i++
        }
        return out
    }

    private fun send(type: Char, payload: ByteArray): Boolean {
        val ch = channel ?: return false
        val buf = ByteBuffer.allocate(5 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(1 + payload.size).put(type.code.toByte()).put(payload).flip()
        return try {
            synchronized(writeLock) { while (buf.hasRemaining()) ch.write(buf) }
            true
        } catch (e: Exception) {
            runCatching { ch.close() }
            false
        }
    }

    val connected: Boolean get() = channel != null && _status.value != Status.INCOMPATIBLE

    /**
     * Calls `Java_org_openmw_EngineActivity_<name>` in the game. Arguments: Boolean, Int, Float or
     * String. With [wait], blocks up to [timeoutMs] for the result; otherwise returns null at once.
     * Returns null when the game is not there, which callers treat as Android treats a missing
     * native: nothing happens.
     */
    fun call(name: String, vararg args: Any, wait: Boolean = false, timeoutMs: Long = 500): Result? {
        if (!connected) return null
        if (natives.isNotEmpty() && !natives.containsKey(name)) {
            if (warned.add(name)) Log.w(TAG, "the game has no native $name (older build?)")
            return null
        }
        val id = if (wait) nextId.getAndIncrement().let { if (it == 0) nextId.getAndIncrement() else it } else 0
        val w = Writer().u32(id).str(name).u8(args.size)
        for (a in args) when (a) {
            is Boolean -> w.u8('Z'.code).u8(if (a) 1 else 0)
            is Int -> w.u8('I'.code).i32(a)
            is Float -> w.u8('F'.code).f32(a)
            is String -> w.u8('S'.code).str(a)
            else -> throw IllegalArgumentException("unsupported argument ${a::class}")
        }
        if (!wait) {
            send('N', w.bytes())
            return null
        }
        val f = CompletableFuture<Result>()
        pending[id] = f
        if (!send('N', w.bytes())) {
            pending.remove(id)
            return null
        }
        return try {
            f.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            pending.remove(id)
            null
        }
    }

    /** Presses or releases a key in the game ('K' frame: u8 down, i32 Android key code). */
    fun key(androidKeyCode: Int, down: Boolean) {
        if (!connected) return
        send('K', Writer().u8(if (down) 1 else 0).i32(androidKeyCode).bytes())
    }

    private class Writer {
        private val out = ByteArrayOutputStream()
        private val b4 = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        fun u8(v: Int) = apply { out.write(v and 0xFF) }
        fun u32(v: Int) = apply { b4.clear(); b4.putInt(v); out.write(b4.array(), 0, 4) }
        fun i32(v: Int) = u32(v)
        fun f32(v: Float) = u32(java.lang.Float.floatToRawIntBits(v))
        fun str(s: String) = apply { val b = s.toByteArray(Charsets.UTF_8); u32(b.size); out.write(b) }
        fun bytes(): ByteArray = out.toByteArray()
    }

    private class Reader(private val b: ByteBuffer) {
        fun u8(): Int = b.get().toInt() and 0xFF
        fun u32(): Int = b.int
        fun i32(): Int = b.int
        fun f32(): Float = b.float
        fun str(): String {
            val n = b.int
            val arr = ByteArray(n)
            b.get(arr)
            return String(arr, Charsets.UTF_8)
        }
        fun bytes(): ByteArray {
            val n = b.int
            val arr = ByteArray(n)
            b.get(arr)
            return arr
        }
    }
}
