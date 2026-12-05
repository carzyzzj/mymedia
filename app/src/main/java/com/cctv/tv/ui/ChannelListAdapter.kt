package com.cctv.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.cctv.tv.R
import com.cctv.tv.databinding.ItemChannelBinding
import com.cctv.tv.model.ChannelCategory
import com.cctv.tv.model.TvChannel

class ChannelListAdapter(
    private val onChannelClick: (TvChannel) -> Unit,
    private val onChannelFocusChanged: (Int) -> Unit,
) : RecyclerView.Adapter<ChannelListAdapter.ChannelViewHolder>() {

    private var channels: List<TvChannel> = emptyList()
    private var playingPid: String? = null
    private var playingName: String? = null
    private var highlightedPosition: Int = -1

    fun submitChannels(
        newChannels: List<TvChannel>,
        currentPlaying: TvChannel?,
        initialHighlight: Int,
    ) {
        channels = newChannels
        playingPid = currentPlaying?.pid?.takeIf { it.isNotBlank() }
        playingName = currentPlaying?.name
        highlightedPosition = if (initialHighlight in channels.indices) initialHighlight else 0
        notifyDataSetChanged()
    }

    fun updatePlayingChannel(currentPlaying: TvChannel?) {
        playingPid = currentPlaying?.pid?.takeIf { it.isNotBlank() }
        playingName = currentPlaying?.name
        notifyDataSetChanged()
    }

    fun updateHighlightedPosition(newPosition: Int) {
        val previous = highlightedPosition
        highlightedPosition = newPosition
        if (previous in channels.indices) notifyItemChanged(previous)
        if (newPosition in channels.indices) notifyItemChanged(newPosition)
    }

    fun getItemAt(position: Int): TvChannel? = channels.getOrNull(position)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChannelViewHolder {
        val binding = ItemChannelBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ChannelViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ChannelViewHolder, position: Int) {
        val channel = channels[position]
        val isPlaying = isSameChannel(channel)
        val isHighlighted = position == highlightedPosition
        holder.bind(channel, isPlaying, isHighlighted)
    }

    override fun getItemCount(): Int = channels.size

    private fun isSameChannel(channel: TvChannel): Boolean {
        if (!playingPid.isNullOrBlank() && channel.pid.isNotBlank()) {
            return channel.pid == playingPid
        }
        return playingName != null && channel.name == playingName
    }

    inner class ChannelViewHolder(
        private val binding: ItemChannelBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    channels.getOrNull(pos)?.let(onChannelClick)
                }
            }
            binding.root.setOnFocusChangeListener { v, hasFocus ->
                val scale = if (hasFocus) 1.02f else 1.0f
                v.animate().scaleX(scale).scaleY(scale).setDuration(120L).start()
                if (hasFocus) {
                    val pos = bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        onChannelFocusChanged(pos)
                    }
                }
            }
        }

        fun bind(channel: TvChannel, isPlaying: Boolean, isHighlighted: Boolean) {
            val context = binding.root.context
            binding.channelNumberText.text = channel.formattedNumber
            binding.channelNameText.text = channel.name

            val subtitle = channel.nowPlaying?.takeIf { it.isNotBlank() }
                ?: if (channel.category == ChannelCategory.WEISHI) {
                    context.getString(R.string.epg_default_weishi)
                } else {
                    context.getString(R.string.epg_default_cctv)
                }
            binding.channelEpgText.text = subtitle

            if (!channel.logoUrl.isNullOrBlank()) {
                binding.channelLogoPlate.visibility = View.INVISIBLE
                binding.channelLogoImage.load(channel.logoUrl) {
                    crossfade(false)
                    listener(
                        onSuccess = { _, _ ->
                            binding.channelLogoPlate.visibility = View.VISIBLE
                        },
                        onError = { _, _ ->
                            binding.channelLogoPlate.visibility = View.INVISIBLE
                        },
                    )
                }
            } else {
                binding.channelLogoPlate.visibility = View.INVISIBLE
            }

            binding.channelPlayingBadge.visibility = if (isPlaying) View.VISIBLE else View.GONE
            binding.root.isSelected = isPlaying
            binding.root.isActivated = isHighlighted

            val scale = if (isHighlighted || binding.root.hasFocus()) 1.02f else 1.0f
            binding.root.scaleX = scale
            binding.root.scaleY = scale

            val numberColor = if (isPlaying || isHighlighted) {
                R.color.tv_accent_red
            } else {
                R.color.tv_text_secondary
            }
            binding.channelNumberText.setTextColor(ContextCompat.getColor(context, numberColor))
        }
    }
}
