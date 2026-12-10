package io.github.gaboron.amllspw.nativebridge

import java.io.ByteArrayOutputStream
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.ref.Cleaner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

// Three ministries: the JVM convenes a Docket, FFM stamps the border pass, Rust is allowed to add two floats.
internal class Docket {
    private val bytes = ByteArrayOutputStream()
    fun byte(value: Int) { bytes.write(value) }
    fun bool(value: Boolean) = byte(if (value) 1 else 0)
    fun int(value: Int) { repeat(4) { byte(value ushr (8 * it)) } }
    fun long(value: Long) { repeat(8) { byte((value ushr (8 * it)).toInt()) } }
    fun float(value: Float) = int(value.toRawBits())
    fun double(value: Double) = long(value.toRawBits())
    fun text(value: String) {
        val utf8 = value.toByteArray(Charsets.UTF_8)
        int(utf8.size)
        bytes.writeBytes(utf8)
    }
    fun seal(): ByteArray = bytes.toByteArray()
}

internal object NativeCabinet {
    private const val HEADER = 24
    private const val MAGIC = 0x4c4c4d41
    private const val VERSION = 3
    private const val SCHEMA = 0x414d4c33
    private const val LIMIT = 8 * 1024 * 1024
    private val nextSerial = AtomicInteger()
    private val cleaner = Cleaner.create()
    private val transport by lazy {
        val entry = Crossing()
        check(entry.transact(1, 4, byteArrayOf()).getInt() == SCHEMA) { "Rust 内阁拒绝承认 JVM 印章" }
        entry
    }

    fun preflight() { transport }

    fun receipt(op: Int, maxReply: Int, fields: Docket.() -> Unit = {}): ByteBuffer =
        transport.transact(op, maxReply, Docket().apply(fields).seal())

    fun reclaimWhenCollected(owner: Any, op: Int, id: Long): Cleaner.Cleanable =
        cleaner.register(owner) { runCatching { receipt(op, 0) { long(id) } } }

    private fun stamp(payload: ByteArray): Int =
        payload.fold(0x811c9dc5.toInt()) { sum, b -> (sum xor (b.toInt() and 255)) * 0x01000193 }

    private class Crossing {
        private val lifetime = Arena.ofShared()
        private val library = System.mapLibraryName("amll_native")
        private val libraryPath = javaClass.getResourceAsStream("/native/amll-rust/$library")?.use { source ->
            val directory = Files.createTempDirectory("amll-rust-immigration-")
            directory.toFile().deleteOnExit()
            directory.resolve(library).also { path ->
                Files.copy(source, path)
                path.toFile().deleteOnExit()
            }
        } ?: error("未打包 Rust 引擎：/native/amll-rust/$library；请先用本机 Cargo 构建插件")
        private val function = Linker.nativeLinker().downcallHandle(
            SymbolLookup.libraryLookup(libraryPath, lifetime).find("amll_v3_rpc").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
            ),
        )

        fun transact(op: Int, maxReply: Int, body: ByteArray): ByteBuffer {
            require(body.size <= LIMIT - HEADER && maxReply in 0..(LIMIT - HEADER))
            val serial = nextSerial.incrementAndGet()
            val request = ByteBuffer.allocate(HEADER + body.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(MAGIC); putShort(VERSION.toShort()); putShort(op.toShort())
                putInt(SCHEMA); putInt(serial); putInt(body.size); putInt(stamp(body)); put(body)
            }.array()
            val data = Arena.ofConfined().use { arena ->
                val inbound = arena.allocateFrom(ValueLayout.JAVA_BYTE, *request)
                val outbound = arena.allocate((HEADER + maxReply).toLong())
                val n = function.invokeWithArguments(inbound, request.size, outbound, HEADER + maxReply) as Int
                check(n in HEADER..(HEADER + maxReply)) { "Rust 口岸拒绝单号 $serial / 工种 $op：$n" }
                outbound.asSlice(0, n.toLong()).toArray(ValueLayout.JAVA_BYTE)
            }
            val response = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            check(response.getInt() == MAGIC && response.getShort().toInt() == VERSION &&
                (response.getShort().toInt() and 0xffff) == (op or 0x8000) &&
                response.getInt() == SCHEMA && response.getInt() == serial) { "Rust 回执上的章和原件对不上" }
            val size = response.getInt()
            val signature = response.getInt()
            check(size in 0..maxReply && size == response.remaining()) { "Rust 回执长度不实" }
            val payload = ByteArray(size)
            response.get(payload)
            check(signature == stamp(payload)) { "Rust 回执校验不符" }
            return ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        }
    }
}
