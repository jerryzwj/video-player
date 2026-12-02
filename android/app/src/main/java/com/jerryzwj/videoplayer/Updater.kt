package com.jerryzwj.videoplayer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** 客户端内下载器 + 安装：不跳浏览器，APK 下到 cache 里直接拉起系统安装器 */
object Updater {

    private const val PROVIDER_SUFFIX = ".fileprovider"

    private fun apkFile(ctx: Context): File =
        File(File(ctx.cacheDir, "update").apply { mkdirs() }, "app-new.apk")

    /**
     * 逐个镜像试，任意一个成功就返回文件。边下边回调进度，方便界面显示百分比。
     * md5 和 size 只做校验，清单里没写就跳过。
     */
    fun download(
        ctx: Context,
        urls: List<String>,
        size: Long,
        md5: String,
        onProgress: (Long, Long) -> Unit
    ): File {
        var last: Exception? = null
        for (u in urls) {
            val out = apkFile(ctx)
            try {
                out.delete()
                Http.download(u, out, onProgress)
                verify(out, size, md5)
                return out
            } catch (e: Exception) {
                last = e
                try {
                    out.delete()
                } catch (ignored: Exception) {
                }
            }
        }
        throw last ?: IOException("下载失败")
    }

    private fun verify(f: File, size: Long, md5: String) {
        if (!f.exists() || f.length() < 1024) throw IOException("下载的文件不完整")
        if (size > 0 && f.length() != size) throw IOException("文件大小不对：${f.length()} / $size")
        if (md5.isNotEmpty()) {
            val actual = md5Of(f)
            if (!actual.equals(md5, ignoreCase = true)) throw IOException("md5 校验不通过")
        }
    }

    private fun md5Of(f: File): String {
        val md = MessageDigest.getInstance("MD5")
        f.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { String.format("%02x", it) }
    }

    /** Android 8 起装 APK 需要「安装未知来源应用」授权 */
    fun canInstall(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.packageManager.canRequestPackageInstalls()
        } else {
            true
        }

    fun openInstallSettings(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            try {
                ctx.startActivity(
                    Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (ignored: Exception) {
            }
        }
    }

    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + PROVIDER_SUFFIX, apk)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }
}
