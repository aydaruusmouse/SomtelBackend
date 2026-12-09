package com.sarif.auto

import android.content.Context
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.sarif.auto.databinding.ItemServedRequestBinding
import java.util.Locale

class ServedRequestsAdapter : RecyclerView.Adapter<ServedRequestsAdapter.VH>() {

    companion object {
        /** e.g. "14 Oct 2026 · 09:10" (or "9:10 AM" when the phone uses 12-hour time). */
        fun formatEntryTime(ctx: Context, timeMs: Long): String {
            val locale = Locale.getDefault()
            val datePart = DateFormat.format(DateFormat.getBestDateTimePattern(locale, "dMMMyyyy"), timeMs)
            val timeSkeleton = if (DateFormat.is24HourFormat(ctx)) "HHmm" else "hmma"
            val timePart = DateFormat.format(DateFormat.getBestDateTimePattern(locale, timeSkeleton), timeMs)
            return "$datePart · $timePart"
        }
    }

    private val items = ArrayList<UssdLogEntry>()

    fun setItems(newItems: List<UssdLogEntry>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val inf = LayoutInflater.from(parent.context)
        val binding = ItemServedRequestBinding.inflate(inf, parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    class VH(private val binding: ItemServedRequestBinding) : RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: UssdLogEntry) {
            val ctx = binding.root.context
            val display = ActivityLogFormatter.legacyDisplay(ctx, entry)
            val cancelled = ActivityLogFormatter.isUserCancelled(ctx, display)

            binding.textActivityTitle.text = display.title
            if (display.where.isBlank()) {
                binding.textActivityWhere.isVisible = false
            } else {
                binding.textActivityWhere.isVisible = true
                binding.textActivityWhere.text = display.where
            }
            binding.textActivitySummary.text = if (entry.to.isNotBlank()) {
                display.summary + "\n" + ctx.getString(R.string.activity_sent_to, entry.to)
            } else {
                display.summary
            }

            val detail = listOf(display.detail, entry.tix).filter { it.isNotBlank() }.joinToString("\n")
            if (detail.isBlank()) {
                binding.textActivityDetail.isVisible = false
            } else {
                binding.textActivityDetail.isVisible = true
                binding.textActivityDetail.text = detail
            }

            binding.textStepTime.text = formatEntryTime(ctx, entry.timeMs)

            when {
                cancelled -> {
                    binding.textStatusBadge.text = ctx.getString(R.string.activity_status_cancelled)
                    binding.textStatusBadge.setBackgroundResource(R.drawable.bg_status_chip_warn)
                    binding.textStatusBadge.setTextColor(
                        ContextCompat.getColor(ctx, R.color.sarif_error)
                    )
                }
                entry.kind == ActivityEntryKind.ERROR -> {
                    binding.textStatusBadge.text = ctx.getString(R.string.activity_status_error)
                    binding.textStatusBadge.setBackgroundResource(R.drawable.bg_status_chip_fail)
                    binding.textStatusBadge.setTextColor(
                        ContextCompat.getColor(ctx, R.color.sarif_error)
                    )
                }
                entry.pendingConfirmation && !entry.transferred -> {
                    binding.textStatusBadge.text = ctx.getString(R.string.activity_status_pending)
                    binding.textStatusBadge.setBackgroundResource(R.drawable.bg_status_chip_pending)
                    binding.textStatusBadge.setTextColor(
                        ContextCompat.getColor(ctx, R.color.sarif_report_bounced_accent)
                    )
                }
                entry.transferred -> {
                    binding.textStatusBadge.text = ctx.getString(R.string.activity_status_success)
                    binding.textStatusBadge.setBackgroundResource(R.drawable.bg_status_chip_ok)
                    binding.textStatusBadge.setTextColor(
                        ContextCompat.getColor(ctx, R.color.sarif_success)
                    )
                }
                else -> {
                    binding.textStatusBadge.text = ctx.getString(R.string.activity_status_failed)
                    binding.textStatusBadge.setBackgroundResource(R.drawable.bg_status_chip_fail)
                    binding.textStatusBadge.setTextColor(
                        ContextCompat.getColor(ctx, R.color.sarif_error)
                    )
                }
            }
        }
    }
}
