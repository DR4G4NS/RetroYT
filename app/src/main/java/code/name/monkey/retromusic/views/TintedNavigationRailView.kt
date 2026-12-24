/*
 * Copyright (c) 2019 Hemanth Savarala.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by
 *  the Free Software Foundation either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 */

package code.name.monkey.retromusic.views

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import code.name.monkey.appthemehelper.util.ATHUtil
import code.name.monkey.retromusic.extensions.accentColor
import code.name.monkey.retromusic.extensions.addAlpha
import code.name.monkey.retromusic.extensions.setItemColors
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.theme.GlassMotion
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigationrail.NavigationRailView

class TintedNavigationRailView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : NavigationRailView(context, attrs, defStyleAttr) {
    private val originalItemPaddingBottom = itemPaddingBottom.coerceAtLeast(0)

    private var motion: GlassMotion? = null
    private val superDispatch = GlassMotion.Dispatch { super.dispatchTouchEvent(it) }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isInEditMode) return
        LiquidGlass.installNavigation(this)
        motion = GlassMotion.attach(this, claimsDrag = true)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        motion?.dispatchTouchEvent(event, superDispatch) ?: super.dispatchTouchEvent(event)

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        motion?.onHoverEvent(event)
        return super.dispatchHoverEvent(event)
    }

    override fun onDetachedFromWindow() {
        motion?.reset()
        super.onDetachedFromWindow()
    }

    // Palette and accent code may repaint the bar; the installed glass pane stays.
    @Deprecated("Deprecated in Java")
    override fun setBackgroundDrawable(background: Drawable?) {
        if (LiquidGlass.keepsGlass(this, background)) return
        @Suppress("DEPRECATION")
        super.setBackgroundDrawable(background)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) return
        val count = (0 until menu.size()).count { menu.getItem(it).isVisible }
        if (count == 0) return
        var nativeMenu: ViewGroup? = null
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child is ViewGroup && child !== headerView) {
                nativeMenu = child
                break
            }
        }
        val menuView = nativeMenu ?: return
        val margin = resources.getDimensionPixelSize(com.google.android.material.R.dimen.mtrl_navigation_rail_margin)
        val header = headerView?.takeIf { it.visibility != GONE }
        val headerMargin = (header?.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
        val topOffset = if (header != null) header.measuredHeight + headerMargin + margin
            else if ((menuGravity and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.TOP) margin else 0
        val menuParams = menuView.layoutParams as? ViewGroup.MarginLayoutParams
        val availableHeight = (measuredHeight - paddingTop - paddingBottom - topOffset -
            (menuParams?.topMargin ?: 0) - (menuParams?.bottomMargin ?: 0)).coerceAtLeast(0)
        val minimumTouchHeight = (48 * resources.displayMetrics.density).toInt()
        val fittedItemHeight = (availableHeight / count).coerceAtLeast(minimumTouchHeight)
        val shifting = labelVisibilityMode == NavigationBarView.LABEL_VISIBILITY_SELECTED ||
            (labelVisibilityMode == NavigationBarView.LABEL_VISIBILITY_AUTO && count > 3)
        val itemWidthSpec = MeasureSpec.makeMeasureSpec(menuView.measuredWidth, MeasureSpec.EXACTLY)
        val naturalHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var contentHeight = 0
        for (index in 0 until menuView.childCount) {
            val child = menuView.getChildAt(index)
            if (child.visibility == GONE) continue
            child.measure(itemWidthSpec, naturalHeightSpec)
            if (!shifting || child.isSelected) {
                contentHeight = maxOf(contentHeight, child.measuredHeight - itemPaddingBottom)
            }
        }
        // Material's shifting measure uses UNSPECIFIED intrinsic heights for every item; a minimum
        // cannot constrain them. Fit native padding instead, keeping labels, icons and touch targets.
        val fittedPadding = (fittedItemHeight - contentHeight).coerceIn(0, originalItemPaddingBottom)
        if (itemPaddingBottom != fittedPadding) itemPaddingBottom = fittedPadding
        if (itemMinimumHeight != fittedItemHeight) itemMinimumHeight = fittedItemHeight
        // Restore item measurements after the bounded intrinsic pass with the final shared height.
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    init {
        if (!isInEditMode) {
            labelVisibilityMode = PreferenceUtil.tabTitleMode

            if (PreferenceUtil.isLiquidGlass) {
                LiquidGlass.styleNavigationItems(this)
            } else if (!PreferenceUtil.materialYou) {
                val iconColor = ATHUtil.resolveColor(context, android.R.attr.colorControlNormal)
                val accentColor = context.accentColor()
                setItemColors(iconColor, accentColor)
                itemRippleColor = ColorStateList.valueOf(accentColor.addAlpha(0.08F))
                itemActiveIndicatorColor = ColorStateList.valueOf(accentColor.addAlpha(0.12F))
            }
        }
    }
}
