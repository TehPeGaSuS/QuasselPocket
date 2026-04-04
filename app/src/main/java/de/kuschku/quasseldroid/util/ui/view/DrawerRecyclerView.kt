/*
 * Quasseldroid - Quassel client for Android
 *
 * Copyright (c) 2020 Janne Mareike Koschinski
 * Copyright (c) 2020 The Quassel Project
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 3 as published
 * by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program. If not, see <http://www.gnu.org/licenses/>.
 */

package de.kuschku.quasseldroid.util.ui.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import androidx.core.graphics.withSave
import de.kuschku.quasseldroid.R
import de.kuschku.quasseldroid.util.ui.fastscroll.views.FastScrollRecyclerView

class DrawerRecyclerView @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null,
  defStyleAttr: Int = 0
) : FastScrollRecyclerView(context, attrs, defStyleAttr) {
  private var mInsetForeground: Drawable? = null
  private val mTempRect = Rect()
  private val maxWidth: Int

  init {
    val a = context.obtainStyledAttributes(
      attrs,
      R.styleable.DrawerRecyclerView, defStyleAttr,
      R.style.Widget_DrawerRecyclerView
    )
    mInsetForeground = a.getDrawable(R.styleable.DrawerRecyclerView_insetBackground)
    a.recycle()

    maxWidth = context.resources.getDimensionPixelSize(R.dimen.navigation_drawer_max_width)
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    super.onMeasure(
      MeasureSpec.makeMeasureSpec(
        MeasureSpec.getSize(widthMeasureSpec).coerceAtMost(maxWidth + paddingLeft + paddingRight),
        MeasureSpec.getMode(widthMeasureSpec)
      ),
      heightMeasureSpec
    )
  }

  override fun draw(canvas: Canvas) {
    super.draw(canvas)
    val width = width
    val height = height
    if (mInsetForeground != null) {
      canvas.withSave {
        canvas.translate(scrollX.toFloat(), scrollY.toFloat())
        // Top
        mTempRect.set(0, 0, width, paddingTop)
        mInsetForeground!!.bounds = mTempRect
        mInsetForeground!!.draw(canvas)
        // Bottom
        mTempRect.set(0, height - paddingBottom, width, height)
        mInsetForeground!!.bounds = mTempRect
        mInsetForeground!!.draw(canvas)
      }
    }
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    if (mInsetForeground != null) {
      mInsetForeground!!.callback = this
    }
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    if (mInsetForeground != null) {
      mInsetForeground!!.callback = null
    }
  }
}
