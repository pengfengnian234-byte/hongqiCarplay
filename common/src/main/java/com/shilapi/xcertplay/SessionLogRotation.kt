package com.shilapi.xcertplay

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 会话日志文件的历史保留。
 *
 * 参照实现 `pg3.b()`（pg3.java:48-68）：每次新建日志写入器都先轮转一次——`previous-2 -> previous-3`、
 * `previous-1 -> previous-2`、当前文件 `-> previous-1`，目标已存在就覆盖，空文件不动。
 * 这样进程重启后上一轮的日志还留在 `.previous-1`，崩溃前的日志拿得到。
 */
internal object SessionLogRotation {

    /** 保留的历史份数（`.previous-1` 到 `.previous-3`）。 */
    const val KEEP = 3

    fun historyFile(current: File, index: Int): File {
        require(index in 1..KEEP) { "history index $index" }
        return File(current.parentFile, current.name + ".previous-$index")
    }

    /**
     * 把当前文件顺移进历史。返回实际移动的文件数（0 到 [KEEP]）。
     * 轮转失败（比如目标被占着）只影响历史文件，不抛出：当前日志照常写。
     */
    fun rotate(current: File): Int {
        var moved = 0
        for (index in KEEP downTo 1) {
            val source = if (index == 1) current else historyFile(current, index - 1)
            if (!source.isFile || source.length() == 0L) continue
            try {
                Files.move(source.toPath(), historyFile(current, index).toPath(), StandardCopyOption.REPLACE_EXISTING)
                moved++
            } catch (_: Exception) {
                // 历史文件挪不动就留着原样，不影响当前这一份。
            }
        }
        return moved
    }
}
