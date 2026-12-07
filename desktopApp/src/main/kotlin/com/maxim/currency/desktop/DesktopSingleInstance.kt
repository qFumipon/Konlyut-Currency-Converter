package com.maxim.currency.desktop

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Path
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/** Local lock and loopback wake signal; no selected text or settings cross the socket. */
internal class DesktopSingleInstance(directory: Path = DesktopStorage.defaultDirectory()) : AutoCloseable {
    private val portFile = Files.createDirectories(directory).resolve("instance.port")
    private val channel = FileChannel.open(Files.createDirectories(directory).resolve("instance.lock"),
        StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)
    private val lock: FileLock? = runCatching { channel.tryLock() }.getOrNull()
    val acquired: Boolean get() = lock != null
    private val active = AtomicBoolean(acquired)
    private val server: ServerSocket? = if (acquired) ServerSocket(0, 4,
        InetAddress.getLoopbackAddress()) else null
    @Volatile var onOpen: (() -> Unit)? = null

    init {
        if (server != null) {
            val listener = server
            Files.writeString(portFile, server.localPort.toString())
            Thread({
                while (active.get()) {
                    runCatching { listener.accept().use { socket ->
                        socket.soTimeout = 1_000
                        if (socket.getInputStream().read() == 1) SwingUtilities.invokeLater { onOpen?.invoke() }
                    } }.onFailure { if (!active.get()) return@Thread }
                }
            }, "Konlyut single instance").apply { isDaemon = true; start() }
        }
    }

    fun notifyExisting(): Boolean = runCatching {
        val port = Files.readString(portFile).trim().toInt()
        Socket(InetAddress.getLoopbackAddress(), port).use { it.getOutputStream().write(1) }
        true
    }.getOrDefault(false)

    override fun close() {
        active.set(false)
        server?.close()
        if (acquired) Files.deleteIfExists(portFile)
        lock?.release()
        channel.close()
    }
}
