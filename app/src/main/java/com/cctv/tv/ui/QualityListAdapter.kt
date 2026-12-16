package com.cctv.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.cctv.tv.R
import com.cctv.tv.databinding.ItemQualityBinding
import com.cctv.tv.model.QualityOption

class QualityListAdapter(
    private val onQualityClick: (QualityOption) -> Unit,
    private val onQualityFocusChanged: (Int) -> Unit,
) : RecyclerView.Adapter<QualityListAdapter.QualityViewHolder>() {

    private var options: List<QualityOption> = emptyList()
    private var activeFn: String = ""
    private var highlightedPosition: Int = 0

    fun submitOptions(
        newOptions: List<QualityOption>,
        currentActiveFn: String,
        initialHighlight: Int,
    ) {
        options = newOptions
        activeFn = currentActiveFn
        highlightedPosition = if (initialHighlight in options.indices) initialHighlight else 0
        notifyDataSetChanged()
    }

    fun updateHighlightedPosition(position: Int) {
        val prev = highlightedPosition
        highlightedPosition = position
        if (prev in options.indices) notifyItemChanged(prev)
        if (position in options.indices) notifyItemChanged(position)
    }

    fun getItemAt(position: Int): QualityOption? = options.getOrNull(position)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): QualityViewHolder {
        val binding = ItemQualityBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return QualityViewHolder(binding)
    }

    override fun onBindViewHolder(holder: QualityViewHolder, position: Int) {
        val option = options[position]
        val isActive = option.fn == activeFn
        val isHighlighted = position == highlightedPosition
        holder.bind(option, isActive, isHighlighted)
    }

    override fun getItemCount(): Int = options.size

    inner class QualityViewHolder(
        private val binding: ItemQualityBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    options.getOrNull(pos)?.let(onQualityClick)
                }
            }
            binding.root.setOnFocusChangeListener { v, hasFocus ->
                val scale = if (hasFocus) 1.02f else 1.0f
                v.animate().scaleX(scale).scaleY(scale).setDuration(110L).start()
                if (hasFocus) {
                    val pos = bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        onQualityFocusChanged(pos)
                    }
                }
            }
        }

        fun bind(option: QualityOption, isActive: Boolean, isHighlighted: Boolean) {
            val context = binding.root.context
            binding.qualityLabelText.text = option.label
            binding.qualityActiveBadge.visibility = if (isActive) View.VISIBLE else View.GONE
            binding.root.isSelected = isActive
            binding.root.isActivated = isHighlighted

            val scale = if (isHighlighted || binding.root.hasFocus()) 1.02f else 1.0f
            binding.root.scaleX = scale
            binding.root.scaleY = scale

            val textColor = if (isActive && !isHighlighted) {
                R.color.tv_accent_red
            } else {
                R.color.tv_text_primary
            }
            binding.qualityLabelText.setTextColor(ContextCompat.getColor(context, textColor))
        }
    }
}
