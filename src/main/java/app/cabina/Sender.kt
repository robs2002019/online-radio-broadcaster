package app.cabina

import android.util.Base64
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Una conexión Icecast, con su propio hilo y reintentos. */
class Sender(private val name: String, private val config: List<String>, private val changed: () -> Unit) {
    private val queue = ArrayBlockingQueue<ByteArray>(200)
    @Volatile private var on = true
    @Volatile private var socket: Socket? = null
    @Volatile var connected = false
    @Volatile var state = "$name: conectando…"

    init { thread { run() } }

    fun send(frame: ByteArray) { if (connected) queue.offer(frame) }

    fun stop() {
        on = false
        try { socket?.close() } catch (e: Exception) { }
    }

    private fun run() {
        val (host, port, mount, user, pass) = config
        while (on) {
            try {
                Socket().use { s ->
                    socket = s
                    s.connect(InetSocketAddress(host, port.toInt()), 10000)
                    s.soTimeout = 10000
                    val out = s.getOutputStream()
                    val auth = Base64.encodeToString("$user:$pass".toByteArray(), Base64.NO_WRAP)
                    out.write(("SOURCE /${mount.removePrefix("/")} HTTP/1.0\r\nAuthorization: Basic $auth\r\n" +
                        "Host: $host\r\nUser-Agent: CabinaRadio/0.5\r\nContent-Type: audio/aac\r\n\r\n").toByteArray())
                    val reply = s.getInputStream().bufferedReader().readLine() ?: "sin respuesta"
                    check(reply.contains("200")) { reply }
                    queue.clear()
                    connected = true
                    state = "● $name: EN VIVO"
                    changed()
                    while (on) out.write(queue.poll(1, TimeUnit.SECONDS) ?: continue)
                }
            } catch (e: Exception) {
                state = "$name: sin conexión (${e.message}). Reintentando…"
            }
            connected = false
            if (on) {
                changed()
                Thread.sleep(5000)
            }
        }
    }
}
