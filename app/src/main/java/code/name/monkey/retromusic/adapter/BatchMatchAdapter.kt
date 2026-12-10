package code.name.monkey.retromusic.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.activities.tageditor.MatchedSong
import code.name.monkey.retromusic.databinding.ItemBatchMatchBinding

/** One row per song matched by the batch tag editor, with a live preview of its new title. */
class BatchMatchAdapter : RecyclerView.Adapter<BatchMatchAdapter.Holder>() {

    private var matches: List<MatchedSong> = emptyList()

    /** Title field of the editor as typed; the rows show what it turns into for each song. */
    var titleTemplate: String = ""
        set(value) {
            field = value
            // Only the preview line of each row depends on the template.
            notifyItemRangeChanged(0, itemCount, PAYLOAD_TITLE)
        }

    fun submit(matches: List<MatchedSong>) {
        val oldSize = this.matches.size
        this.matches = matches
        notifyItemRangeRemoved(0, oldSize)
        notifyItemRangeInserted(0, matches.size)
    }

    private companion object {
        const val PAYLOAD_TITLE = "title"
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder(
        ItemBatchMatchBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun getItemCount(): Int = matches.size

    override fun onBindViewHolder(holder: Holder, position: Int) =
        holder.bind(matches[position], titleTemplate)

    class Holder(private val binding: ItemBatchMatchBinding) : RecyclerView.ViewHolder(binding.root) {

        fun bind(match: MatchedSong, titleTemplate: String) {
            binding.title.text = match.fileName
            val preview = if (titleTemplate.isBlank()) "" else {
                binding.root.context.getString(R.string.batch_new_title, match.expand(titleTemplate))
            }
            binding.text.text = listOf(match.path.substringBeforeLast('/', ""), preview)
                .filter { it.isNotEmpty() }
                .joinToString("\n")
        }
    }
}
