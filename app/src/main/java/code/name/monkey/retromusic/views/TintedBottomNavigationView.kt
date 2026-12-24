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
import android.view.MotionEvent
import code.name.monkey.appthemehelper.ThemeStore
import code.name.monkey.appthemehelper.util.ATHUtil
import code.name.monkey.retromusic.extensions.addAlpha
import code.name.monkey.retromusic.extensions.setItemColors
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.theme.GlassMotion
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.google.android.material.bottomnavigation.BottomNavigationView
import dev.chrisbanes.insetter.applyInsetter

class TintedBottomNavigationView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : BottomNavigationView(context, attrs, defStyleAttr) {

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

    init {
        if (!isInEditMode) {
            // Liquid Glass floats the bar 12dp in from each side; keep every destination inside it.
            // Set before Insetter records its initial padding so inset dispatch preserves it.
            if (PreferenceUtil.isLiquidGlass) {
                val gutter = (16 * resources.displayMetrics.density).toInt()
                setPaddingRelative(gutter, paddingTop, gutter, paddingBottom)
            }
            // If we are in Immersive mode we have to just set empty OnApplyWindowInsetsListener as
            // bottom, start, and end padding is always applied (with the help of OnApplyWindowInsetsListener) to
            // BottomNavigationView to dodge the system navigation bar (so we basically clear that listener).
            if (PreferenceUtil.isFullScreenMode) {
                setOnApplyWindowInsetsListener { _, insets ->
                    insets
                }
            } else {
                applyInsetter {
                    type(navigationBars = true) {
                        padding(vertical = true)
                        margin(horizontal = true)
                    }
                }
            }

            labelVisibilityMode = PreferenceUtil.tabTitleMode

            if (PreferenceUtil.isLiquidGlass) {
                LiquidGlass.styleNavigationItems(this)
            } else if (!PreferenceUtil.materialYou) {
                val iconColor = ATHUtil.resolveColor(context, android.R.attr.colorControlNormal)
                val accentColor = ThemeStore.accentColor(context)
                setItemColors(iconColor, accentColor)
                itemRippleColor = ColorStateList.valueOf(accentColor.addAlpha(0.08F))
                itemActiveIndicatorColor = ColorStateList.valueOf(accentColor.addAlpha(0.12F))
            }
        }
    }
}
