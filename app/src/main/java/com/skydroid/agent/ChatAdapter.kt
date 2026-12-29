package com.skydroid.agent

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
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

            val (align, bgColor, textColor, metaColor, radii) = when (msg.role) {
                ChatRole.USER_APP -> BubbleStyle(
                    Gravity.END,
                    ContextCompat.getColor(ctx, R.color.md_primary_container),
                    ContextCompat.getColor(ctx, R.color.md_on_primary_container),
                    ContextCompat.getColor(ctx, R.color.md_primary),
                    floatArrayOf(dp(22), dp(22), dp(22), dp(22), dp(6), dp(6), dp(22), dp(22))
                )
                ChatRole.USER_ISLAND -> BubbleStyle(
                    Gravity.END,
                    ContextCompat.getColor(ctx, R.color.md_tertiary_container),
                    ContextCompat.getColor(ctx, R.color.md_on_tertiary_container),
                    ContextCompat.getColor(ctx, R.color.md_tertiary),
                    floatArrayOf(dp(22), dp(22), dp(22), dp(22), dp(6), dp(6), dp(22), dp(22))
                )
                ChatRole.AI -> BubbleStyle(
                    Gravity.START,
                    ContextCompat.getColor(ctx, R.color.md_surface_container_high),
                    ContextCompat.getColor(ctx, R.color.md_on_surface),
                    ContextCompat.getColor(ctx, R.color.md_on_surface_variant),
                    floatArrayOf(dp(22), dp(22), dp(22), dp(22), dp(22), dp(22), dp(6), dp(6))
                )
                ChatRole.ACTION -> BubbleStyle(
                    Gravity.START,
                    ContextCompat.getColor(ctx, R.color.md_secondary_container),
                    ContextCompat.getColor(ctx, R.color.md_on_secondary_container),
                    ContextCompat.getColor(ctx, R.color.md_secondary),
                    floatArrayOf(dp(18), dp(18), dp(18), dp(18), dp(18), dp(18), dp(6), dp(6))
                )
                ChatRole.ERROR -> BubbleStyle(
                    Gravity.START,
                    ContextCompat.getColor(ctx, R.color.md_error_container),
                    ContextCompat.getColor(ctx, R.color.md_error),
                    ContextCompat.getColor(ctx, R.color.md_error),
                    floatArrayOf(dp(18), dp(18), dp(18), dp(18), dp(18), dp(18), dp(6), dp(6))
                )
                ChatRole.SYSTEM -> BubbleStyle(
                    Gravity.CENTER_HORIZONTAL,
                    Color.argb(180, 27, 32, 44),
                    ContextCompat.getColor(ctx, R.color.md_on_surface_variant),
                    ContextCompat.getColor(ctx, R.color.md_on_surface_variant),
                    floatArrayOf(dp(999), dp(999), dp(999), dp(999), dp(999), dp(999), dp(999), dp(999))
                )
            }

            row.gravity = align
            tvText.setTextColor(textColor)
            tvMeta.setTextColor(metaColor)
            tvMeta.visibility = if (msg.meta.isBlank()) View.GONE else View.VISIBLE
            bubble.background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadii = radii
            }
        }
    }

    private data class BubbleStyle(
        val gravity: Int,
        val bgColor: Int,
        val textColor: Int,
        val metaColor: Int,
        val radii: FloatArray
    )
}
