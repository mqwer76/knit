@file:JvmName("FileMoves_androidKt")

package androidx.datastore.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption

/**
 * 测试专用覆盖（仅 app/src/test，生产代码不受影响）：androidx datastore 1.3.0 的
 * `FileMoves_androidKt.atomicMoveTo` 在 Windows 上不带 `REPLACE_EXISTING`，同一 DataStore 文件
 * 第二次写必然报 "Unable to rename … multiple instances"（Linux `rename(2)` 原生替换，故 CI 无感）。
 * 这里用相同类/方法签名补上替换语义；Windows 下遇到并发读句柄占用（DataStoreSubscribeRaceTest
 * 的并行 collector）时短暂重试，源文件已被另一写搬走而目标已存在时视为成功。POSIX 行为保持原子替换。
 */
fun atomicMoveTo(
    source: File,
    target: File,
) {
    if (File.separatorChar != '\\') {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
        return
    }
    var last: IOException? = null
    repeat(MAX_ATTEMPTS) {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return
        } catch (e: NoSuchFileException) {
            // Another writer already moved the temp file into place.
            if (target.exists()) return
            last = e
        } catch (e: IOException) {
            last = e
        }
        Thread.sleep(RETRY_MS)
    }
    throw last ?: IOException("Unable to rename ${source.path} to ${target.path}")
}

private const val MAX_ATTEMPTS = 500
private const val RETRY_MS = 3L
