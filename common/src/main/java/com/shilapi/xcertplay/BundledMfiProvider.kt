package com.shilapi.xcertplay

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Process
import android.provider.OpenableColumns
import java.io.FileNotFoundException

/** Same-app, read-only access to the bundled offline MFi credentials under assets/op_mfi/. */
class BundledMfiProvider : ContentProvider() {
    override fun onCreate() = true

    private fun filename(uri: Uri): String {
        if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("Private provider")
        return BundledMfiSelection.assetName(requireNotNull(context).packageName, uri.toString())
            ?: throw FileNotFoundException("Unknown bundled document")
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only document")
        return requireNotNull(context).assets.openFd("op_mfi/${filename(uri)}")
    }

    override fun getType(uri: Uri): String {
        filename(uri)
        return "application/octet-stream"
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val name = filename(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(
                columns.map { column ->
                    when (column) {
                        OpenableColumns.DISPLAY_NAME -> "内置 · $name"
                        OpenableColumns.SIZE -> openAssetFile(uri, "r").use { it.length }
                        else -> null
                    }
                },
            )
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Read-only")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only")

    companion object {
        @Volatile
        private var availability: Boolean? = null

        /** 资产所在目录：优先 op_mfi（v2 打包名），兼容 v603 的 offline-mfi。 */
        val ASSET_DIRS = arrayOf("op_mfi", "offline-mfi")

        fun available(context: Context): Boolean {
            availability?.let { return it }
            return synchronized(this) {
                availability ?: ASSET_DIRS.any { dir ->
                    // 参照实现 22hs5 同款判据：assets.list("offline-mfi") 含 certificate.p7b；
                    // 再核对两个文件可读（压缩/平台差异用 open 读首字节判断）。
                    val names = runCatching { context.assets.list(dir)?.toList() }.getOrNull().orEmpty()
                    "certificate.p7b" in names && "identity.pk8" in names &&
                        arrayOf("certificate.p7b", "identity.pk8").all { name ->
                            runCatching { context.assets.openFd("$dir/$name").use { it.length > 0 } }
                                .getOrElse {
                                    runCatching {
                                        context.assets.open("$dir/$name").use { it.read() >= 0 }
                                    }.getOrDefault(false)
                                }
                        }
                }.also { availability = it }
            }
        }
    }
}
