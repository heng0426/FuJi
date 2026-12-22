package com.xiaofu.daily.sync

import java.io.File
import java.security.MessageDigest

/**
 * 同步照片文件安全校验与原子落盘工具（纯 JDK，零 Android 依赖）。
 */
object SyncPhotoFiles {
    /** 与 BackupManager.PHOTO_NAME 完全一致，防路径穿越 */
    val PHOTO_NAME = Regex("""[A-Za-z0-9][A-Za-z0-9._-]{0,127}""")

    fun isValidName(name: String): Boolean = PHOTO_NAME.matches(name)

    fun sha256Hex(file: File): String = MessageDigest.getInstance("SHA-256").run {
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                update(buf, 0, n)
            }
        }
        digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

    /** 把临时文件原子迁入目标照片目录；已有同名文件则跳过并删除临时文件 */
    fun commitTempFile(tempFile: File, targetDir: File, fileName: String): Boolean {
        if (!isValidName(fileName)) {
            tempFile.delete()
            return false
        }
        targetDir.mkdirs()
        val target = File(targetDir, fileName)
        if (target.isFile) {
            tempFile.delete()
            return true
        }
        if (tempFile.renameTo(target)) return true
        return runCatching {
            tempFile.copyTo(target, overwrite = true)
            tempFile.delete()
            true
        }.getOrElse {
            tempFile.delete()
            false
        }
    }
}
