package com.dawncourse.core.data.repository

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 缓存仅用于这一条签名链，保留资源、原信封和修订下限的原子一致性。 */
internal class StaticAndroidReleaseStore(
    private val file: File,
    private val syncParent: ((File) -> Unit)? = null,
) {
    fun read(codec: StaticAndroidManifestCodec): StaticAndroidRelease? =
        read(codec::decode, StaticAndroidManifest::resources, ::decodeStaticResources)

    /** 先验证原信封，再按其签名约束读取紧随其后的固定长度对象。 */
    fun <M, S> read(
        decodeManifest: (ByteArray) -> M,
        descriptors: (M) -> List<StaticAndroidObject>,
        decodeSnapshot: (M, List<ByteArray>) -> S,
    ): S? {
        if (Files.notExists(file.toPath())) return null
        return DataInputStream(file.inputStream().buffered()).use { input ->
            val length = input.readInt()
            require(length in 1..STATIC_MANIFEST_LIMIT)
            val manifest = decodeManifest(ByteArray(length).also(input::readFully))
            val objects = descriptors(manifest).map { descriptor ->
                ByteArray(descriptor.size).also(input::readFully)
            }
            require(input.read() == -1)
            decodeSnapshot(manifest, objects)
        }
    }

    fun write(envelope: ByteArray, objects: List<ByteArray>) {
        writeStaticCacheFile(file, syncParent) { stream ->
            DataOutputStream(stream.buffered()).apply {
                writeInt(envelope.size)
                write(envelope)
                for (bytes in objects) write(bytes)
                flush()
            }
        }
    }
}

/** 先同步内容，再原子替换。依赖掉电后目录项仍有效的调用方须提供父目录同步器。 */
internal fun writeStaticCacheFile(file: File, syncParent: ((File) -> Unit)? = null, write: (FileOutputStream) -> Unit) {
    val pending = File.createTempFile("static-android-v1-", ".pending", file.parentFile)
    try {
        FileOutputStream(pending).use { stream ->
            write(stream)
            stream.fd.sync()
        }
        Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        syncParent?.invoke(requireNotNull(file.absoluteFile.parentFile))
    } finally {
        Files.deleteIfExists(pending.toPath())
    }
}
