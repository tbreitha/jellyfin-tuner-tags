package org.jellyfin.mobile.tt.auto

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Tuner-Tags: Kacheln der Übersicht im Auto anordnen und ausblenden (am Handy). Ziehgriff ≡ zum Verschieben,
 * Häkchen = Kachel zeigen. Gleiche Reihenfolge wie Halten + Ziehen im Auto ([TtTileOrder]).
 */
class TtTileOrderActivity : ComponentActivity() {
    private val order = ArrayList<String>()
    private val hidden = HashSet<String>()
    private lateinit var adapter: TileAdapter
    private lateinit var touch: ItemTouchHelper

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Kacheln im Auto"
        load()
        adapter = TileAdapter()
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@TtTileOrderActivity)
            adapter = this@TtTileOrderActivity.adapter
            clipToPadding = false
        }
        touch = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                val a = from.bindingAdapterPosition
                val b = to.bindingAdapterPosition
                if (a < 0 || b < 0) return false
                order.add(b, order.removeAt(a))
                adapter.notifyItemMoved(a, b)
                save()
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            // Verschieben nur über den Griff (sonst kollidiert es mit dem Häkchen)
            override fun isLongPressDragEnabled() = false
        })
        touch.attachToRecyclerView(list)

        val hint = TextView(this).apply {
            text = "Reihenfolge der Kacheln in der Übersicht von Android Auto. Am Griff ≡ ziehen zum Verschieben, " +
                "Häkchen weg = Kachel ausblenden. Im Auto geht das Verschieben auch direkt: im geteilten Bildschirm " +
                "(„+ Karte“) eine Kachel gedrückt halten und ziehen (nur im Stand)."
            setPadding(dp(16), dp(16), dp(16), dp(8))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        val reset = Button(this).apply {
            text = "Standard wiederherstellen"
            setOnClickListener {
                TtTileOrder.reset(this@TtTileOrderActivity)
                load()
                @SuppressLint("NotifyDataSetChanged")
                adapter.notifyDataSetChanged()
            }
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                fitsSystemWindows = true
                addView(
                    TextView(this@TtTileOrderActivity).apply {
                        text = "Kacheln im Auto"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        setPadding(dp(16), dp(16), dp(16), 0)
                    },
                )
                addView(hint)
                addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                addView(reset, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(dp(16), dp(8), dp(16), dp(16))
                })
            },
        )
    }

    private fun load() {
        order.clear()
        order.addAll(TtTileOrder.order(this))
        hidden.clear()
        hidden.addAll(TtTileOrder.hidden(this))
    }

    private fun save() = TtTileOrder.save(this, order, hidden)

    private inner class Holder(val row: LinearLayout, val handle: TextView, val check: CheckBox, val label: TextView) : RecyclerView.ViewHolder(row)

    private inner class TileAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = order.size

        @SuppressLint("ClickableViewAccessibility")
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val handle = TextView(parent.context).apply {
                text = "≡"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(0xF9, 0x73, 0x16))
            }
            val check = CheckBox(parent.context)
            val label = TextView(parent.context).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f) }
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(4), dp(16), dp(4))
                addView(handle, LinearLayout.LayoutParams(dp(48), dp(48)))
                addView(check)
                addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val holder = Holder(row, handle, check, label)
            handle.setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) touch.startDrag(holder)
                false
            }
            return holder
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val key = order[position]
            holder.label.text = TtTileOrder.label(key)
            holder.check.setOnCheckedChangeListener(null)
            holder.check.isChecked = key !in hidden
            holder.label.alpha = if (key in hidden) 0.5f else 1f
            holder.check.setOnCheckedChangeListener { _, checked ->
                val k = order.getOrNull(holder.bindingAdapterPosition) ?: return@setOnCheckedChangeListener
                if (checked) hidden.remove(k) else hidden.add(k)
                holder.label.alpha = if (checked) 1f else 0.5f
                save()
            }
        }
    }
}
