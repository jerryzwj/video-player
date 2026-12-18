package com.jerryzwj.videoplayer

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * 自己画的圆角弹窗。系统 AlertDialog 那层灰白方块跟这套深色 UI 完全不合，
 * 所以标题、行、按钮全部自己铺：圆角底板 + 按下涟漪 + 遥控器聚焦绿框。
 *
 * 统一用 [AlertDialog] 当壳（这样返回键、焦点、窗口层级都还是系统那套），
 * 只把 window 背景清成透明，内容换成 [bg_dialog] 圆角底板。
 */
object Dialogs {

    private fun dp(a: Activity, v: Int): Int = (v * a.resources.displayMetrics.density).toInt()

    private fun shell(a: Activity, root: View, widthRatio: Float = 0.74f, maxWidthPx: Int = Int.MAX_VALUE): AlertDialog {
        val dlg = AlertDialog.Builder(a).setView(root).create()
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val w = minOf((a.resources.displayMetrics.widthPixels * widthRatio).toInt(), maxWidthPx)
        dlg.window?.setLayout(
            w,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        return dlg
    }

    private fun row(a: Activity, text: String, onClick: () -> Unit): TextView {
        val t = TextView(a).apply {
            this.text = text
            textSize = 16f
            setTextColor(a.getColor(R.color.tv_text))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(a, 14), dp(a, 12), dp(a, 14), dp(a, 12))
            background = a.getDrawable(R.drawable.bg_dialog_row)
            isFocusable = true
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(a, 8) }
            setOnClickListener { onClick() }
        }
        return t
    }

    /**
     * 列表型弹窗：标题 + 若干行 + 取消。
     * [markIndex] 会把那一行标成 ●（DNS / 界面模式这类当前生效项）。
     * 需要先建出来再 show 的调用方，用 [listDialog] 拿到对象自行 show。
     */
    fun list(
        a: Activity,
        title: String,
        items: List<String>,
        markIndex: Int = -1,
        cancelText: String = "取消",
        maxWidthDp: Int = 0,
        onPick: (Int) -> Unit,
        onCancel: (() -> Unit)? = null
    ): AlertDialog = listDialog(a, title, items, markIndex, cancelText, maxWidthDp, onPick, onCancel).also { it.show() }

    fun listDialog(
        a: Activity,
        title: String,
        items: List<String>,
        markIndex: Int = -1,
        cancelText: String = "取消",
        maxWidthDp: Int = 0,
        onPick: (Int) -> Unit,
        onCancel: (() -> Unit)? = null
    ): AlertDialog {
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = a.getDrawable(R.drawable.bg_dialog)
            setPadding(dp(a, 16), dp(a, 16), dp(a, 16), dp(a, 12))
        }
        box.addView(TextView(a).apply {
            text = title
            textSize = 17f
            setTextColor(a.getColor(R.color.tv_text))
            setPadding(dp(a, 8), 0, dp(a, 8), dp(a, 12))
        })

        val rowsBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        var dlgRef: AlertDialog? = null
        items.forEachIndexed { i, s ->
            val label = if (i == markIndex) "● " + s else s
            val row = row(a, label) {
                try { dlgRef?.dismiss() } catch (e: Exception) { }
                onPick(i)
            }
            rowsBox.addView(row)
        }
        // 行少的时候让弹窗自适应高度，行多（DNS 六档、倍速七档）才给上限并滚动。
        // 上限按当前窗口实际高度算：横屏全屏时屏幕只有 1080 高，用竖屏的 displayMetrics 会撑出屏幕。
        val winH = try {
            a.window.decorView.height
        } catch (e: Exception) {
            0
        }
        val availH = if (winH > 0) winH else a.resources.displayMetrics.heightPixels
        val maxH = (availH * 0.72f).toInt()
        box.addView(ScrollView(a).apply {
            isFillViewport = false
            addView(rowsBox)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                if (items.size > 4) maxH else ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        box.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(btn(a, cancelText) {
                try { dlgRef?.dismiss() } catch (e: Exception) { }
                onCancel?.invoke()
            })
        })

        val maxW = if (maxWidthDp > 0) dp(a, maxWidthDp) else Int.MAX_VALUE
        val dlg = shell(a, box, 0.62f, maxW)
        dlgRef = dlg
        dlg.setOnShowListener {
            val first = if (markIndex >= 0) rowsBox.getChildAt(markIndex) else rowsBox.getChildAt(0)
            first?.requestFocus()
        }
        return dlg
    }

    /**
     * 弹窗按钮。[primary] 是真操作（立即更新、确定这类），用绿底 on-accent 字；
     * 否则是次操作（稍后、取消、关闭），卡片底绿字。两种都带圆角底，互相留 12dp 不粘连。
     */
    fun btn(a: Activity, text: String, primary: Boolean = false, onClick: () -> Unit): TextView = TextView(a).apply {
        this.text = text
        textSize = 16f
        setTextColor(a.getColor(if (primary) R.color.tv_on_accent else R.color.tv_accent))
        gravity = Gravity.CENTER
        setPadding(dp(a, 22), dp(a, 10), dp(a, 22), dp(a, 10))
        background = a.getDrawable(
            if (primary) R.drawable.bg_dialog_btn_primary else R.drawable.bg_dialog_btn
        )
        isFocusable = true
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(a, 12) }
        setOnClickListener { onClick() }
    }

    /** 输入型弹窗的一个输入框：提示语 + 默认值，[uri] 按网址键盘处理 */
    data class InputField(val hint: String, val default: String = "", val uri: Boolean = false)

    /**
     * 输入型弹窗：标题 + 一到多个输入框 + 确定/取消。
     * 确定时按框顺序回传去掉首尾空格的文本；空校验由调用方做。
     */
    fun input(
        a: Activity,
        title: String,
        fields: List<InputField>,
        positive: String = "确定",
        onOk: (List<String>) -> Unit
    ): AlertDialog {
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = a.getDrawable(R.drawable.bg_dialog)
            setPadding(dp(a, 16), dp(a, 16), dp(a, 16), dp(a, 12))
        }
        box.addView(TextView(a).apply {
            text = title
            textSize = 17f
            setTextColor(a.getColor(R.color.tv_text))
            setPadding(dp(a, 8), 0, dp(a, 8), dp(a, 12))
        })
        val edits = ArrayList<EditText>()
        fields.forEach { f ->
            val et = EditText(a).apply {
                setHint(f.hint)
                setText(f.default)
                inputType = if (f.uri)
                    android.text.InputType.TYPE_TEXT_VARIATION_URI
                else
                    android.text.InputType.TYPE_CLASS_TEXT
                maxLines = 1
                setTextColor(a.getColor(R.color.tv_text))
                setHintTextColor(a.getColor(R.color.tv_text_sub))
                setPadding(dp(a, 14), dp(a, 10), dp(a, 14), dp(a, 10))
                background = a.getDrawable(R.drawable.bg_dialog_row)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(a, 10) }
                setSelection(f.default.length)
            }
            edits.add(et)
            box.addView(et)
        }
        var dlgRef: AlertDialog? = null
        box.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(a, 10), 0, 0)
            addView(btn(a, "取消") { try { dlgRef?.dismiss() } catch (e: Exception) { } })
            addView(btn(a, positive, true) {
                try { dlgRef?.dismiss() } catch (e: Exception) { }
                onOk(edits.map { it.text.toString().trim() })
            })
        })
        val dlg = shell(a, box, 0.86f)
        dlgRef = dlg
        dlg.setOnShowListener { edits.firstOrNull()?.requestFocus() }
        dlg.show()
        return dlg
    }

    /** 文字型弹窗：标题 + 正文（可滚）+ 一个或两个按钮 */
    fun message(
        a: Activity,
        title: String,
        message: String,
        positive: String,
        onOk: () -> Unit,
        negative: String? = null,
        onCancel: (() -> Unit)? = null
    ): AlertDialog {
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = a.getDrawable(R.drawable.bg_dialog)
            setPadding(dp(a, 16), dp(a, 16), dp(a, 16), dp(a, 12))
        }
        box.addView(TextView(a).apply {
            text = title
            textSize = 17f
            setTextColor(a.getColor(R.color.tv_text))
            setPadding(dp(a, 8), 0, dp(a, 8), dp(a, 10))
        })
        val msg = TextView(a).apply {
            text = message
            textSize = 15f
            setTextColor(a.getColor(R.color.tv_text_sub))
            setPadding(dp(a, 8), 0, dp(a, 8), 0)
        }
        box.addView(msg)

        var dlgRef: AlertDialog? = null
        box.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(a, 10), 0, 0)
            if (negative != null) {
                addView(btn(a, negative) {
                    try { dlgRef?.dismiss() } catch (e: Exception) { }
                    onCancel?.invoke()
                })
            }
            addView(btn(a, positive, true) {
                try { dlgRef?.dismiss() } catch (e: Exception) { }
                onOk()
            })
        })
        val dlg = shell(a, box)
        dlgRef = dlg
        dlg.setOnShowListener { msg.requestFocus() }
        dlg.show()
        return dlg
    }

    /**
     * 进度弹窗（客户端内更新用）：标题 + 文本 + 进度条 + 取消。
     * 返回对象，调用方自己更新文本和进度。
     */
    class ProgressHolder(val dlg: AlertDialog, val text: TextView, val bar: ProgressBar)

    fun progress(
        a: Activity,
        title: String,
        negative: String,
        onCancel: () -> Unit
    ): ProgressHolder {
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = a.getDrawable(R.drawable.bg_dialog)
            setPadding(dp(a, 16), dp(a, 16), dp(a, 16), dp(a, 12))
        }
        box.addView(TextView(a).apply {
            text = title
            textSize = 17f
            setTextColor(a.getColor(R.color.tv_text))
            setPadding(dp(a, 8), 0, dp(a, 8), dp(a, 10))
        })
        val text = TextView(a).apply {
            this.text = "正在下载…"
            textSize = 15f
            setTextColor(a.getColor(R.color.tv_text_sub))
            setPadding(dp(a, 8), 0, dp(a, 8), dp(a, 10))
        }
        box.addView(text)
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(a.getColor(R.color.tv_accent))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(a, 4)
            ).apply { leftMargin = dp(a, 8); rightMargin = dp(a, 8) }
        }
        box.addView(bar)

        var dlgRef: AlertDialog? = null
        box.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(a, 12), 0, 0)
            addView(btn(a, negative) {
                try { dlgRef?.dismiss() } catch (e: Exception) { }
                onCancel()
            })
        })
        val dlg = shell(a, box)
        dlgRef = dlg
        dlg.setCancelable(false)
        dlg.show()
        return ProgressHolder(dlg, text, bar)
    }
}
