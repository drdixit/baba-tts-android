package com.babatts.overlay.ui

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.babatts.overlay.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Settings → Open-source licences: every credited component, grouped by licence. */
object LicencesDialog {

    fun show(context: Context, onOpenUrl: (String) -> Unit, onShown: (AlertDialog) -> Unit) {
        val credits = Credits.parse(
            context.resources.openRawResource(R.raw.credits).bufferedReader().use { it.readText() }
        )
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
        val primary = ContextCompat.getColor(context, R.color.baba_text_primary)
        val muted = ContextCompat.getColor(context, R.color.baba_text_muted)
        val uiFont = ResourcesCompat.getFont(context, R.font.font_baba_ui)
        val displayFont = ResourcesCompat.getFont(context, R.font.font_baba_display)
        val rowBackground = TypedValue().also {
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
        }.resourceId

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        container.addView(TextView(context).apply {
            setText(R.string.licences_intro)
            setTextColor(muted)
            typeface = uiFont
            textSize = 13f
            setPadding(0, 0, 0, dp(4))
        })
        for ((licence, group) in Credits.grouped(credits)) {
            container.addView(TextView(context).apply {
                text = licence.title
                setTextColor(primary)
                typeface = displayFont
                textSize = 15f
                setPadding(0, dp(16), 0, dp(4))
            })
            for (credit in group) {
                container.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48)
                    setPadding(0, dp(6), 0, dp(6))
                    setBackgroundResource(rowBackground)
                    isClickable = true
                    isFocusable = true
                    addView(TextView(context).apply {
                        text = credit.name
                        setTextColor(primary)
                        typeface = uiFont
                        textSize = 14f
                    })
                    addView(TextView(context).apply {
                        text = credit.copyright.lineSequence().first()
                        setTextColor(muted)
                        typeface = uiFont
                        textSize = 12f
                    })
                    setOnClickListener { showDetail(context, credit, licence, onOpenUrl, onShown) }
                })
            }
        }
        onShown(
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.licences_title)
                .setView(ScrollView(context).apply { addView(container) })
                .setPositiveButton(android.R.string.ok, null)
                .show()
        )
    }

    private fun showDetail(
        context: Context,
        credit: Credit,
        licence: Licence,
        onOpenUrl: (String) -> Unit,
        onShown: (AlertDialog) -> Unit
    ) {
        val body = buildList {
            add(credit.copyright)
            if (credit.notice.isNotBlank()) add(credit.notice)
            credit.noticeFile?.let(Credits::noticeRes)?.let { add(readRaw(context, it)) }
            add(credit.url)
            add(licence.title)
            licence.textRes?.let { res ->
                add(readRaw(context, res))
            }
        }.joinToString("\n\n")
        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(credit.name)
            .setMessage(body)
        val termsUrl = licence.termsUrl
        if (termsUrl != null) {
            builder.setPositiveButton(R.string.licences_view_terms) { _, _ -> onOpenUrl(termsUrl) }
            builder.setNegativeButton(android.R.string.cancel, null)
        } else {
            builder.setPositiveButton(android.R.string.ok, null)
        }
        onShown(builder.show())
    }

    private fun readRaw(context: Context, res: Int): String =
        context.resources.openRawResource(res).bufferedReader().use { it.readText() }.trim()
}
