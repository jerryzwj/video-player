package com.jerryzwj.videoplayer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.OutputStream

/**
 * 下载保存目录：用系统文件选择器点选（SAF），不写路径。
 * 选一次就持久化，重启 App 仍然有效；没选过时返回 null，界面提示先选目录。
 *
 * 同名文件不再重复建：已经存在就直接打开它覆盖写 / 追加写，
 * 这样「暂停后继续」「同一个任务重下」都不会在目录里堆出一堆 (1)(2)(3)。
 *
 * 落盘失败时的异常信息里带上目录名和原始原因，下载页那行红字就能看出卡在哪一步。
 */
object SafDir {

    private const val PREF = "vc_tv"
    private const val K_URI = "down_dir_uri"
    private const val K_NAME = "down_dir_name"

    fun uri(ctx: Context): Uri? =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(K_URI, null)?.let { Uri.parse(it) }

    fun label(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(K_NAME, "").orEmpty()

    fun save(ctx: Context, uri: Uri) {
        val name = try {
            val id = DocumentsContract.getTreeDocumentId(uri)
            id.substringAfterLast(':').ifEmpty { "已选目录" }
        } catch (e: Exception) {
            "已选目录"
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(K_URI, uri.toString())
            .putString(K_NAME, name)
            .apply()
    }

    /** 把 uri 授权改成长久有效，不然重启后写不进去 */
    fun keepPermission(ctx: Context, uri: Uri) {
        try {
            ctx.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Exception) {
        }
    }

    private fun mimeOf(name: String): String = when {
        name.endsWith(".ts", true) -> "video/mp2t"
        name.endsWith(".mp4", true) -> "video/mp4"
        name.endsWith(".mkv", true) -> "video/x-matroska"
        name.endsWith(".flv", true) -> "video/x-flv"
        else -> "application/octet-stream"
    }

    /** 目录下按显示名找已有文档 */
    fun find(ctx: Context, name: String): Uri? {
        val tree = uri(ctx) ?: return null
        val treeDoc = DocumentsContract.buildDocumentUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree)
        )
        val children = try {
            DocumentsContract.buildChildDocumentsUriUsingTree(
                tree, DocumentsContract.getDocumentId(treeDoc)
            )
        } catch (e: Exception) {
            return null
        }
        try {
            ctx.contentResolver.query(
                children,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME
                ),
                null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val dn = c.getString(1) ?: continue
                    if (dn == name) {
                        val id = c.getString(0) ?: continue
                        return DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    }
                }
            }
        } catch (e: Exception) {
        }
        return null
    }

    /**
     * 覆盖写：已有同名文件就直接重写它，没有才新建。
     * 有的存储不认 "wt" 这个模式，会抛 Unsupported mode，那就退回默认模式再来一次。
     */
    fun open(ctx: Context, name: String, mime: String = ""): OutputStream {
        val m = if (mime.isEmpty()) mimeOf(name) else mime
        val exist = find(ctx, name)
        if (exist != null) {
            for (mode in arrayOf("wt", "")) {
                try {
                    val os = if (mode.isEmpty()) {
                        ctx.contentResolver.openOutputStream(exist)
                    } else {
                        ctx.contentResolver.openOutputStream(exist, mode)
                    }
                    if (os != null) return os
                } catch (e: Exception) {
                }
            }
            // 已有文件怎么都打不开，删掉重建
            try {
                DocumentsContract.deleteDocument(ctx.contentResolver, exist)
            } catch (e: Exception) {
            }
        }
        val tree = uri(ctx) ?: throw IllegalStateException("还没有选保存目录，去「设置 → 下载保存目录」选一个")
        val docUri = DocumentsContract.buildDocumentUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree)
        )
        val created = try {
            DocumentsContract.createDocument(ctx.contentResolver, docUri, m, name)
        } catch (e: Exception) {
            throw IllegalStateException(
                "在「" + label(ctx) + "」建不了文件（" + (e.message ?: "目录不允许写入") +
                    "），换一个子文件夹再试"
            )
        } ?: throw IllegalStateException("在「" + label(ctx) + "」建不了文件，换一个子文件夹再试")
        return ctx.contentResolver.openOutputStream(created)
            ?: throw IllegalStateException("文件建好了但打不开输出流，换个目录再试")
    }

    /** 追加写（续传用）：文件不存在或存储不支持追加时返回 null，由调用方退化成从头写 */
    fun append(ctx: Context, name: String): OutputStream? {
        val doc = find(ctx, name) ?: return null
        return try {
            ctx.contentResolver.openOutputStream(doc, "wa")
        } catch (e: Exception) {
            null
        }
    }

    fun delete(ctx: Context, name: String): Boolean {
        val doc = find(ctx, name) ?: return false
        return try {
            DocumentsContract.deleteDocument(ctx.contentResolver, doc)
        } catch (e: Exception) {
            false
        }
    }

    /** 兼容老调用：在选中目录下建一个文件并拿到输出流 */
    fun create(ctx: Context, name: String, mime: String = "application/octet-stream"): OutputStream =
        open(ctx, name, mime)
}
