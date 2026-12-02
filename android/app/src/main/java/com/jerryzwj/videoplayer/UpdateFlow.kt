package com.jerryzwj.videoplayer

import android.app.Activity

/**
 * 检查更新 + 客户端内下载安装，首页和设置页共用一套流程。
 * 弹窗全部走 [Dialogs] 的圆角样式，不跳浏览器、不跳第三方应用。
 */
object UpdateFlow {

    @Volatile
    private var checking = false

    fun check(a: Activity, manual: Boolean, onTip: (String) -> Unit) {
        if (checking) return
        checking = true
        if (manual) onTip("正在检查更新…")
        val (curName, curCode) = AppInfo.version(a)
        Thread {
            val info = try {
                Update.check(curCode)
            } catch (e: Exception) {
                null
            }
            a.runOnUiThread {
                checking = false
                if (a.isFinishing) return@runOnUiThread
                if (info == null || info.versionCode <= curCode) {
                    onTip(if (manual) "已是最新版本 $curName" else "")
                    return@runOnUiThread
                }
                prompt(a, info, onTip)
            }
        }.start()
    }

    private fun prompt(a: Activity, info: Update.Info, onTip: (String) -> Unit) {
        val sb = StringBuilder()
        sb.append("新版本 ").append(info.versionName)
        if (info.size > 0) sb.append(" · ").append(String.format("%.1f MB", info.size / 1048576.0))
        if (info.notes.isNotEmpty()) {
            // 更新说明只显示前两条，剩下的用「共 N 条」带走，弹窗不至于撑满整屏
            val lines = info.notes.split("\n").filter { it.isNotBlank() }
            sb.append("\n\n").append(lines.take(2).joinToString("\n"))
            if (lines.size > 2) sb.append("\n…共 ").append(lines.size).append(" 条更新说明")
        }
        Dialogs.message(
            a,
            title = "发现新版本",
            message = sb.toString(),
            positive = "立即更新",
            onOk = { download(a, info, onTip) },
            negative = "稍后"
        )
    }

    private fun download(a: Activity, info: Update.Info, onTip: (String) -> Unit) {
        var cancelled = false
        val holder = Dialogs.progress(a, "正在更新到 " + info.versionName, "取消") { cancelled = true }
        Thread {
            try {
                val apk = Updater.download(a, info.apkUrls, info.size, info.md5) { done, total ->
                    val pct = if (total > 0) ((done * 100) / total).toInt() else 0
                    a.runOnUiThread {
                        if (!cancelled && !a.isFinishing) {
                            holder.bar.progress = pct
                            holder.text.text = "正在下载…" + pct + "%"
                        }
                    }
                }
                a.runOnUiThread {
                    holder.dlg.dismiss()
                    if (cancelled || a.isFinishing) return@runOnUiThread
                    if (!Updater.canInstall(a)) {
                        onTip("需要先允许「安装未知来源应用」，打开后再点一次检查更新")
                        Updater.openInstallSettings(a)
                        return@runOnUiThread
                    }
                    try {
                        Updater.install(a, apk)
                        onTip("下载完成，请在弹出的安装界面确认")
                    } catch (e: Exception) {
                        onTip("拉起安装失败：" + (e.message ?: "未知错误"))
                    }
                }
            } catch (e: Exception) {
                a.runOnUiThread {
                    holder.dlg.dismiss()
                    if (!a.isFinishing) onTip("下载失败：" + Http.describe(e, info.apkUrls.firstOrNull().orEmpty()))
                }
            }
        }.start()
    }
}
