package com.deckvault.offline.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.deckvault.offline.data.DeckRepository
import com.deckvault.offline.databinding.ItemDeckBinding
import com.deckvault.offline.model.SavedDeck
import com.deckvault.offline.optimizer.CompressionPreset

class DeckAdapter(
    private val onOpen: (SavedDeck) -> Unit,
    private val onPin: (SavedDeck) -> Unit,
    private val onCategoryClick: (SavedDeck) -> Unit,
    private val onMore: (SavedDeck, View) -> Unit
) : ListAdapter<SavedDeck, DeckAdapter.DeckViewHolder>(DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DeckViewHolder {
        val binding = ItemDeckBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return DeckViewHolder(binding)
    }

    override fun onBindViewHolder(holder: DeckViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class DeckViewHolder(private val binding: ItemDeckBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(deck: SavedDeck) {
            if (deck.category.isNotBlank()) {
                binding.tvDeckCategory.visibility = View.VISIBLE
                binding.tvDeckCategory.text = deck.category
                binding.tvDeckCategory.setOnClickListener { onCategoryClick(deck) }
            } else {
                binding.tvDeckCategory.visibility = View.GONE
                binding.tvDeckCategory.setOnClickListener(null)
            }

            binding.tvDeckTitle.text = deck.title
            binding.tvDeckUrl.text = deck.sourceUrl
            val sizeText = DeckRepository.formatBytes(deck.totalBytes)

            val preset = CompressionPreset.fromId(deck.optimizationPreset)
            val optSuffix = if (preset != CompressionPreset.ORIGINAL) {
                val presetShort = preset.label.substringBefore(" (")
                if (deck.originalBytes > deck.totalBytes && deck.originalBytes > 0L) {
                    val pct = (((deck.originalBytes - deck.totalBytes) * 100L) / deck.originalBytes).toInt()
                    " • $presetShort (-$pct%)"
                } else {
                    " • $presetShort"
                }
            } else {
                ""
            }

            binding.tvDeckStats.text = "${deck.fileCount} files • $sizeText$optSuffix • Ready Offline"

            binding.root.setOnClickListener { onOpen(deck) }
            binding.btnOpen.setOnClickListener { onOpen(deck) }
            binding.btnPin.setOnClickListener { onPin(deck) }
            binding.btnMore.setOnClickListener { onMore(deck, it) }
        }
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<SavedDeck>() {
            override fun areItemsTheSame(oldItem: SavedDeck, newItem: SavedDeck): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: SavedDeck, newItem: SavedDeck): Boolean =
                oldItem == newItem
        }
    }
}
