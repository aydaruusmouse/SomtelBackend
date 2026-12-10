package com.sarif.auto

import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout

/** Wraps a screen so pulling down from the top reloads its data. */
object PullToRefresh {
    fun wrap(content: View, onRefresh: () -> Unit): SwipeRefreshLayout {
        val srl = SwipeRefreshLayout(content.context)
        srl.addView(content, ViewGroup.LayoutParams(-1, -1))
        val scroller = findScroller(content)
        srl.setOnChildScrollUpCallback { _, _ -> scroller?.canScrollVertically(-1) == true }
        srl.setOnRefreshListener {
            try { onRefresh() } finally { srl.postDelayed({ srl.isRefreshing = false }, 600) }
        }
        return srl
    }

    private fun findScroller(v: View): View? {
        if (v is NestedScrollView || v is ScrollView || v is RecyclerView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findScroller(v.getChildAt(i))?.let { return it }
        return null
    }
}
