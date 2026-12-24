package com.yegorkapomidorka.headswap.ui

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.yegorkapomidorka.headswap.MainActivity
import com.yegorkapomidorka.headswap.R

/**
 * Меню помощи: затемнение и «лесенка» пилюль справа над кнопкой (?); крестик встаёт ровно на место кнопки,
 * поэтому колонку якорим по её экранным координатам, а не по отступам.
 */
object HelpMenu {
    fun show(host: MainActivity, anchor: View, knownCount: Int) {
        val dialog = Dialog(host, R.style.Theme_Headswap_Dialog)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(content(host, dialog, anchor, knownCount), FrameLayout.LayoutParams(MATCH, MATCH))
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(MATCH, MATCH)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.6f)
        }
        dialog.show()
    }

    private fun content(host: MainActivity, dialog: Dialog, anchor: View, knownCount: Int): View {
        val c = host
        val root = FrameLayout(c).apply { setOnClickListener { dialog.dismiss() } }
        val items = listOf(
            Triple(R.string.help_known, R.drawable.ic_car, knownCount) to { host.showKnown() },
            Triple(R.string.help_diag, R.drawable.ic_doc_search, 0) to { host.showDiag() },
            Triple(R.string.help_faq, R.drawable.ic_faq, 0) to { host.showFaq() },
        )
        val column = c.vbox(12).apply {
            alpha = 0f      // до выравнивания по кнопке, иначе кадр мигнёт в углу
            for ((spec, go) in items) {
                val (label, icon, badge) = spec
                addView(pill(host, c.getString(label), icon, badge) { dialog.dismiss(); go() }, lp(WRAP, WRAP).apply { gravity = Gravity.END })
            }
            addView(
                FrameLayout(c).apply {
                    background = c.shape(c.clr(R.color.pri), 18)
                    isClickable = true
                    contentDescription = c.getString(R.string.help_btn_desc)
                    setOnClickListener { dialog.dismiss() }
                    addView(c.icon(R.drawable.ic_close, 24, c.clr(R.color.onpri)), FrameLayout.LayoutParams(c.dp(24), c.dp(24), Gravity.CENTER))
                },
                lp(c.dp(56), c.dp(56)).apply { gravity = Gravity.END },
            )
        }
        val pos = FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END)
        root.addView(column, pos)
        root.post {
            val r = IntArray(2).also { root.getLocationOnScreen(it) }
            val a = IntArray(2).also { anchor.getLocationOnScreen(it) }
            pos.marginEnd = if (c.isRtl()) a[0] - r[0] else (r[0] + root.width) - (a[0] + anchor.width)
            pos.bottomMargin = (r[1] + root.height) - (a[1] + anchor.height)
            column.layoutParams = pos
            column.alpha = 1f
        }
        return root
    }

    private fun pill(host: MainActivity, label: String, iconRes: Int, badge: Int, onClick: () -> Unit): View {
        val c = host
        return c.hbox(12).apply {
            pad(c, 8, 8, 20, 8)
            background = c.rippleBg(c.shape(c.clr(R.color.surf), 28), 28)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(
                FrameLayout(c).apply {
                    background = c.oval(c.clr(R.color.pric))
                    addView(c.icon(iconRes, 22, c.clr(R.color.onpric)), FrameLayout.LayoutParams(c.dp(22), c.dp(22), Gravity.CENTER))
                },
                lp(c.dp(40), c.dp(40)),
            )
            addView(c.text(label, 16f, 600))
            if (badge > 0) addView(counter(host, badge))
        }
    }

    private fun counter(host: MainActivity, n: Int): View = host.text("$n", 13f, 700, host.clr(R.color.surf)).apply {
        background = host.shape(host.clr(R.color.warn), 11)
        gravity = Gravity.CENTER
        minWidth = host.dp(22)
        minHeight = host.dp(22)
        pad(host, 6, 0, 6, 0)
    }
}
