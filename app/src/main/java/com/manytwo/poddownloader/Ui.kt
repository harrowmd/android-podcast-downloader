package com.manytwo.poddownloader

import android.app.Activity
import android.content.Context
import android.text.Html
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.RoundedCornersTransformation
import com.google.android.material.button.MaterialButton

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

/** Plain text from a feed's HTML description. */
fun plain(html: String): String =
    Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString().replace(Regex("￼"), "").replace(Regex("\n{3,}"), "\n\n").trim()

/** One list row: a picture (or an emoji), a title, two lines of detail and an optional button. */
data class Row(
    val key: String,
    val title: String,
    val meta: String = "",
    val meta2: String = "",
    val image: String? = null,
    val icon: String? = null,
    val action: String? = null,
)

class RowAdapter(
    private val onClick: (Row) -> Unit,
    private val onAction: (Row) -> Unit = {},
    private val onLong: (Row) -> Unit = {},
) : ListAdapter<Row, RowAdapter.VH>(object : DiffUtil.ItemCallback<Row>() {
    override fun areItemsTheSame(a: Row, b: Row) = a.key == b.key
    override fun areContentsTheSame(a: Row, b: Row) = a == b
}) {
    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val box: View = v.findViewById(R.id.iconBox)
        val image: ImageView = v.findViewById(R.id.image)
        val icon: TextView = v.findViewById(R.id.icon)
        val title: TextView = v.findViewById(R.id.title)
        val meta: TextView = v.findViewById(R.id.meta)
        val meta2: TextView = v.findViewById(R.id.meta2)
        val action: MaterialButton = v.findViewById(R.id.action)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false))

    override fun onBindViewHolder(h: VH, i: Int) {
        val r = getItem(i)
        h.box.isVisible = r.image != null || r.icon != null
        if (r.image != null) {
            h.icon.text = ""
            h.image.isVisible = true
            h.image.load(r.image.ifEmpty { null }) {
                crossfade(true)
                transformations(RoundedCornersTransformation(h.image.context.dp(8).toFloat()))
                listener(onError = { _, _ -> h.icon.text = "🎙" })
            }
            if (r.image.isEmpty()) h.icon.text = "🎙"
        } else {
            h.image.isVisible = false
            h.icon.text = r.icon ?: ""
        }
        h.title.text = r.title
        h.meta.text = r.meta; h.meta.isVisible = r.meta.isNotEmpty()
        h.meta2.text = r.meta2; h.meta2.isVisible = r.meta2.isNotEmpty()
        h.action.isVisible = r.action != null
        h.action.text = r.action
        h.action.setOnClickListener { onAction(r) }
        h.itemView.setOnClickListener { onClick(r) }
        h.itemView.setOnLongClickListener { onLong(r); true }
    }
}

/** A screen: a top bar (optional back button, title, subtitle, optional ⋮) above [body], clear of the system bars. */
class Screen(val activity: Activity, title: String, back: Boolean) {
    val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    val bar = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.dp(8), activity.dp(8), activity.dp(4), activity.dp(4))
    }
    val titleView = TextView(activity).apply {
        text = title; textSize = 20f; maxLines = 2
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    }
    val more = ImageButton(activity).apply {
        setImageResource(R.drawable.ic_more); contentDescription = "Menu"
        background = null; minimumWidth = activity.dp(48); minimumHeight = activity.dp(48); isVisible = false
    }
    val list = RecyclerView(activity).apply {
        layoutManager = LinearLayoutManager(activity)
        clipToPadding = false
    }

    init {
        if (back) bar.addView(ImageButton(activity).apply {
            setImageResource(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            contentDescription = "Back"; background = null
            minimumWidth = activity.dp(48); minimumHeight = activity.dp(48)
            setOnClickListener { activity.onBackPressed() }
        })
        titleView.setPadding(activity.dp(if (back) 4 else 12), 0, 0, 0)
        bar.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(more)
        root.addView(bar)
        activity.setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val s = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.updatePadding(left = s.left, top = s.top, right = s.right)
            list.updatePadding(bottom = s.bottom)
            insets
        }
    }

    fun addButton(text: String, tonal: Boolean = false, onClick: () -> Unit): MaterialButton {
        val b = MaterialButton(activity, null,
            if (tonal) com.google.android.material.R.attr.materialButtonOutlinedStyle else com.google.android.material.R.attr.materialButtonStyle)
        b.text = text
        b.setOnClickListener { onClick() }
        bar.addView(b, bar.childCount - 1)
        return b
    }

    /** Adds the list last, filling the rest of the screen. */
    fun addList() = root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
}
