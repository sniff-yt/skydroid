package com.skydroid.agent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

class ChatAdapter : RecyclerView.Adapter<ChatAdapter.VH>() {
    private val items = mutableListOf<ChatMessage>()

    fun submit(list: List<ChatMessage>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_chat_message, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val row: LinearLayout = itemView.findViewById(R.id.chatRow)
        private val bubble: LinearLayout = itemView.findViewById(R.id.chatBubble)
        private val tvText: TextView = itemView.findViewById(R.id.tvMsgText)
        private val tvMeta: TextView = itemView.findViewById(R.id.tvMsgMeta)

        private fun dp(v: Int): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), itemView.resources.displayMetrics)

        fun bind(msg: ChatMessage) {
            val ctx = itemView.context
            tvText.text = msg.text
            tvMeta.text = msg.meta

            val isMultiLineSys = msg.role == ChatRole.SYSTEM && (msg.text.contains('\n') || msg.text.length > 44)
            val sysRadius = if (isMultiLineSys) dp(18) else dp(999)

            val style = when (msg.role) {
                ChatRole.USER_APP -> BubbleStyle(
                    Gravity.END,
                    ContextCompat.getColor(ctx, R.color.md_primary),
                    ContextCompat.getColor(ctx, R.color.md_on_primary),
                    Color.argb(205, 255, 255, 255),
                    floatArrayOf(dp(22), dp(22), dp(22), dp(22), dp(8), dp(8), dp(22), dp(22)),
                    strokeColor = 0
                )
                ChatRole.USER_ISLAND -> BubbleStyle(
                    Gravity.END,
                    ContextCompat.getColor(ctx, R.color.md_primary_container),
                    ContextCompat.getColor(ctx, R.color.md_on_primary_container),
                    ContextCompat.getColor(ctx, R.color.md_primary),
                    floatArrayOf(dp(22), dp(22), dp(22), dp(22), dp(8), dp(8), dp(22), dp(22)),
                    strokeColor = Color.argb(65, 78, 141, 245)
                )
                ChatRole.AI -> BubbleStyle(
                    Gravity.START,
                    ContextCompat.getColor(ctx, R.color.md_surface_container_high),
                    ContextCompat.getColor(ctx, R.color.md_on_surface),
                    ContextCompat.getColor(ctx, R.color.md_on_surface_variant),
                    floatArrayOf(dp(22), dp(22), dp(22), dp(22), dp(22), dp(22), dp(8), dp(8)),
                    strokeColor = Color.argb(40, 255, 255, 255)
                )
                ChatRole.ACTION -> {
                    val isSpecial = msg.meta.contains("browse", ignoreCase = true) ||
                        msg.meta.contains("macro", ignoreCase = true) ||
                        msg.meta.contains("reflex", ignoreCase = true) ||
                        msg.text.startsWith("browse(") || msg.text.startsWith("macro(")
                    BubbleStyle(
                        Gravity.START,
                        ContextCompat.getColor(ctx, if (isSpecial) R.color.md_tertiary_container else R.color.md_secondary_container),
                        ContextCompat.getColor(ctx, if (isSpecial) R.color.md_on_tertiary_container else R.color.md_on_secondary_container),
                        ContextCompat.getColor(ctx, if (isSpecial) R.color.md_tertiary else R.color.md_secondary),
                        floatArrayOf(dp(18), dp(18), dp(18), dp(18), dp(18), dp(18), dp(8), dp(8)),
                        strokeColor = if (isSpecial) Color.argb(85, 142, 130, 255) else Color.argb(60, 52, 199, 123)
                    )
                }
                ChatRole.ERROR -> BubbleStyle(
                    Gravity.START,
                    ContextCompat.getColor(ctx, R.color.md_error_container),
                    ContextCompat.getColor(ctx, R.color.md_error),
                    Color.argb(210, 255, 130, 130),
                    floatArrayOf(dp(18), dp(18), dp(18), dp(18), dp(18), dp(18), dp(8), dp(8)),
                    strokeColor = Color.argb(85, 255, 107, 107)
                )
                ChatRole.SYSTEM -> BubbleStyle(
                    Gravity.CENTER_HORIZONTAL,
                    ContextCompat.getColor(ctx, R.color.md_surface_container),
                    ContextCompat.getColor(ctx, R.color.md_on_surface_variant),
                    ContextCompat.getColor(ctx, R.color.md_on_surface_variant),
                    floatArrayOf(sysRadius, sysRadius, sysRadius, sysRadius, sysRadius, sysRadius, sysRadius, sysRadius),
                    strokeColor = Color.argb(30, 255, 255, 255)
                )
            }

            row.gravity = style.gravity
            tvText.setTextColor(style.textColor)
            tvText.gravity = if (msg.role == ChatRole.SYSTEM && !isMultiLineSys) Gravity.CENTER else Gravity.START
            tvMeta.setTextColor(style.metaColor)
            tvMeta.visibility = if (msg.meta.isBlank()) View.GONE else View.VISIBLE
            val maxW = (ctx.resources.displayMetrics.widthPixels * if (msg.role == ChatRole.SYSTEM) 0.84f else 0.78f).toInt()
            bubble.layoutParams = (bubble.layoutParams as? LinearLayout.LayoutParams)?.also {
                it.width = LinearLayout.LayoutParams.WRAP_CONTENT
            }
            tvText.maxWidth = (maxW - dp(28).toInt()).coerceAtLeast(180)
            bubble.background = GradientDrawable().apply {
                setColor(style.bgColor)
                cornerRadii = style.radii
                if (style.strokeColor != 0) setStroke(1, style.strokeColor)
            }

            // Quick copy on long-press of the bubble frame
            bubble.setOnLongClickListener {
                val cb = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("SkyDroid", msg.text))
                Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
                true
            }
        }
    }

    private data class BubbleStyle(
        val gravity: Int,
        val bgColor: Int,
        val textColor: Int,
        val metaColor: Int,
        val radii: FloatArray,
        val strokeColor: Int
    )
}
