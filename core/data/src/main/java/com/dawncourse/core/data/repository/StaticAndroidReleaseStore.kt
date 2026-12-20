package com.dawncourse.core.data.repository

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 缓存仅用于这一条签名链，保留资源、原信封和修订下限的原子一致性。 */
internal class StaticAndroidReleaseStore(private val file: File) {
    fun read(codec: StaticAndroidManifestCodec): StaticAndroidRelease? {
        if (Files.notExists(file.toPath())) return null
        return DataInputStream(file.inputStream().buffered()).use { input ->
            val length = input.readInt()
            require(length in 1..STATIC_MANIFEST_LIMIT)
            val manifest = codec.decode(ByteArray(length).also(input::readFully))
            val objects = manifest.resources.map { descriptor ->
                ByteArray(descriptor.size).also(input::readFully)
            }
            require(input.read() == -1)
            decodeStaticResources(manifest, objects)
        }
    }

    fun write(envelope: ByteArray, objects: List<ByteArray>) {
        val pending = File.createTempFile("static-android-v1-", ".pending", file.parentFile)
        try {
            FileOutputStream(pending).use { stream ->
                DataOutputStream(stream.buffered()).apply {
                    writeInt(envelope.size)
                    write(envelope)
                    for (bytes in objects) write(bytes)
                    flush()
                }
                stream.fd.sync()
            }
            // 只有原子替换成功才推进内存修订。临时文件从不参与冷启动授权。
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(pending.toPath())
        }
    }
}
