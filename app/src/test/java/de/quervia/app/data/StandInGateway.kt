package de.quervia.app.data

import java.io.Closeable
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

/** A gateway on this machine that gives the answers put in with [answer], one for each request, and keeps the bodies of the [requests]. */
internal class StandInGateway : Closeable {
    val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val requests = ConcurrentLinkedQueue<String>()
    private val answers = ConcurrentLinkedQueue<String>()

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                client.use {
                    val input = it.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(input.read().takeIf { byte -> byte >= 0 }?.toChar() ?: break)
                    val length = Regex("Content-Length: *(\\d+)", RegexOption.IGNORE_CASE).find(head)?.groupValues?.get(1)?.toInt() ?: 0
                    val body = ByteArray(length)
                    DataInputStream(input).readFully(body)
                    requests += String(body, Charsets.UTF_8)
                    it.getOutputStream().write(answers.poll()!!.toByteArray())
                }
            }
        }
    }

    fun answer(status: String, body: String, vararg headers: String) {
        answers += "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\n" +
            headers.joinToString("") { "$it\r\n" } + "Connection: close\r\n\r\n$body"
    }

    override fun close() = socket.close()
}
