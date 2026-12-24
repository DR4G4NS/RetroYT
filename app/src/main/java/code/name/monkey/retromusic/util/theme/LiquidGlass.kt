package code.name.monkey.retromusic.util.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.doOnAttach
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePaddingRelative
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.views.StatusBarView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.tabs.TabLayout
import java.util.function.Consumer

/** Native optical panes share one live backdrop per window; every control remains a real Material view. */
object LiquidGlass {
    /** Tint/clarity belong to the material; the ambient canvas and foreground stay readable. */
    internal fun materialColor(context: Context, colorRes: Int,
        tint: Int? = PreferenceUtil.liquidGlassTintColor,
        transparency: Int = PreferenceUtil.liquidGlassTransparency): Int {
        val base = ContextCompat.getColor(context, colorRes)
        val mixed = if (tint == null) base else ColorUtils.blendARGB(ColorUtils.setAlphaComponent(base, 255),
            ColorUtils.setAlphaComponent(tint, 255), .28f)
        val alpha = if (colorRes == R.color.glass_pane || colorRes == R.color.glass_control) {
            LiquidGlassOptics.fromTransparency(transparency).surfaceAlpha(Color.alpha(base))
        } else Color.alpha(base)
        return ColorUtils.setAlphaComponent(mixed, alpha)
    }

    fun applyContent(root: View) = applyContent(root, translucent = false)

    fun applyContent(root: View, translucent: Boolean) {
        if (!PreferenceUtil.isLiquidGlass) return
        val sheet = enclosingSheet(root)
        val windowAmbient = sheet?.getTag(R.id.liquid_glass_sheet_ambient) as? GlassAmbientDrawable
        if (sheet != null && sheet !== root && windowAmbient != null) {
            // Palette/fullscreen updates reuse the stationary window ambience.
            root.background = null
            styleSheetSurface(sheet)
        } else if (root.background !is GlassAmbientDrawable) {
            val ambient = GlassAmbientDrawable(root, translucent)
            val activityRoot = findActivity(root.context)?.findViewById<View>(android.R.id.content)
            (activityRoot?.background as? GlassAmbientDrawable)?.mirrorArtworkTo(ambient)
            root.background = ambient
        }
        backdropFor(root)
        applySurfaces(root)
    }

    fun applySurfaces(root: View) {
        if (!PreferenceUtil.isLiquidGlass) return
        val surface = MaterialColors.getColor(root, com.google.android.material.R.attr.colorSurface)
        val container = MaterialColors.getColor(root, com.google.android.material.R.attr.colorSurfaceContainerLow, Color.TRANSPARENT)
        fun style(view: View) {
            // A theme pass after onShow must preserve the picker's unsaved sample.
            if (view.id == R.id.colorPreview) return
            when (view) {
                is GlassMaterialCardView -> view.installGlass()
                is MaterialCardView -> {
                    view.setCardBackgroundColor(materialColor(view.context, R.color.glass_pane))
                    view.strokeColor = ContextCompat.getColor(view.context, R.color.glass_rim)
                    view.strokeWidth = 1
                    view.cardElevation = 0f
                    if (view.radius < 1f) view.radius = LiquidGlassDrawable.MIN_RADIUS_DP * view.resources.displayMetrics.density
                }
                is MaterialToolbar -> installBar(view)
                is NavigationBarView -> installNavigation(view)
                is TabLayout -> installTabs(view)
                is Chip -> styleChip(view)
                is MaterialButton -> styleButton(view, container)
                is AppBarLayout -> {
                    view.backgroundTintList = null
                    view.setBackgroundColor(Color.TRANSPARENT)
                    // AppBar draws this separately from its background over the status inset.
                    // An opaque foreground would cut the window ambience off at a hard line.
                    view.statusBarForeground = null
                    // Tag editors configure their app bar after onContentChanged styles it.
                    view.doOnAttach { view.statusBarForeground = null }
                    view.elevation = 0f
                }
                is StatusBarView -> view.setBackgroundColor(Color.TRANSPARENT)
                else -> if ((view.background as? ColorDrawable)?.color == surface) {
                    view.setBackgroundColor(Color.TRANSPARENT)
                }
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) style(view.getChildAt(index))
        }
        style(root)
        invalidateBackdrop(root)
    }

    /** Call when decoded artwork replaces a placeholder, never from the playback position ticker. */
    fun invalidateBackdrop(view: View) {
        if (!PreferenceUtil.isLiquidGlass) return
        backdropFor(view).invalidate()
    }

    fun setArtwork(view: View, artwork: Drawable?) {
        if (!PreferenceUtil.isLiquidGlass) return
        val surface = MaterialColors.getColor(view, com.google.android.material.R.attr.colorSurface)
        if ((view.background as? ColorDrawable)?.color == surface) view.setBackgroundColor(Color.TRANSPARENT)
        val snapshot by lazy(LazyThreadSafetyMode.NONE) { GlassArtworkSnapshot.copy(artwork) }
        // A dialog has its own content root. Update its ambience as well as the activity,
        // otherwise the full RetroYT player only changes the hidden window underneath it.
        var ancestor: View? = view
        while (ancestor != null) {
            val ambient = ancestor.background as? GlassAmbientDrawable
            if (ambient != null) {
                ambient.setArtworkSnapshot(snapshot)
                invalidateBackdrop(ancestor)
                break
            }
            ancestor = ancestor.parent as? View
        }
        val root = findActivity(view.context)?.findViewById<View>(android.R.id.content) ?: view.rootView
        if (root !== ancestor) (root.background as? GlassAmbientDrawable)?.setArtworkSnapshot(snapshot)
        backdropFor(root).invalidate()
    }

    /** Use inside a Glide bitmap/palette callback while the resource is still leased. */
    fun setArtworkBitmap(view: View, artwork: Bitmap) {
        setArtwork(view, BitmapDrawable(view.resources, artwork))
    }

    fun clearArtwork(view: View) = setArtwork(view, null)

    /** Components re-skin themselves (BottomSheetBehavior, palette code); an installed pane wins. */
    internal fun keepsGlass(view: View, replacement: Drawable?) =
        PreferenceUtil.isLiquidGlass && view.background is LiquidGlassDrawable && replacement !is LiquidGlassDrawable

    internal fun installPane(view: View, radius: Float, strong: Boolean = false,
        marginHorizontal: Float = 0f, marginVertical: Float = 0f,
        softEdges: Boolean = marginHorizontal > 0f || marginVertical > 0f) {
        if (!PreferenceUtil.isLiquidGlass || view.background is LiquidGlassDrawable) return
        view.backgroundTintList = null
        view.background = LiquidGlassDrawable(view, radius, strong, marginHorizontal, marginVertical, softEdges)
        view.elevation = 0f
    }

    /** Toolbars float as rounded islands; their glow lives in the margin. */
    internal fun installBar(view: View) {
        if (!PreferenceUtil.isLiquidGlass || view.background is LiquidGlassDrawable) return
        if (view is Toolbar) {
            // Titles and actions clear the curved ends of the island instead of hugging them.
            val gutter = (12 * view.resources.displayMetrics.density).toInt()
            view.setPaddingRelative(view.paddingStart + gutter, view.paddingTop, view.paddingEnd + gutter, view.paddingBottom)
        }
        installPane(view, BAR_RADIUS, marginHorizontal = BAR_MARGIN_H, marginVertical = BAR_MARGIN_V)
    }

    /**
     * Tab strips become a segmented pill. The island inset is a layout margin (not a drawn margin),
     * so every tab cell lies inside the pill and labels centre on what the eye sees.
     */
    internal fun installTabs(view: View) {
        if (!PreferenceUtil.isLiquidGlass || view.background is LiquidGlassDrawable) return
        val density = view.resources.displayMetrics.density
        val inset = (BAR_MARGIN_H * density).toInt()
        val verticalInset = (BAR_MARGIN_V * density).toInt()
        val hasLayoutMargins = view.layoutParams is ViewGroup.MarginLayoutParams
        if (hasLayoutMargins) {
            view.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                marginStart += inset
                marginEnd += inset
                topMargin += verticalInset
                bottomMargin += verticalInset
            }
        }
        // Material draws the active indicator at the view's bottom; keep it inside the
        // same visible capsule as its label rather than below an inset background.
        installPane(view, PILL_RADIUS, marginVertical = if (hasLayoutMargins) 0f else BAR_MARGIN_V, softEdges = true)
    }

    internal fun installNavigation(view: View) =
        installPane(view, NAVIGATION_RADIUS, strong = true, marginHorizontal = CONTROL_MARGIN_H, marginVertical = BAR_MARGIN_V)

    internal fun installLocalMiniPlayer(view: View) {
        if (!PreferenceUtil.isLiquidGlass || view.background is LiquidGlassDrawable) return
        val gutter = (CONTROL_MARGIN_H * view.resources.displayMetrics.density).toInt()
        view.updatePaddingRelative(start = view.paddingStart + gutter, end = view.paddingEnd + gutter)
        installPane(view, NAVIGATION_RADIUS, strong = true, marginHorizontal = CONTROL_MARGIN_H, marginVertical = BAR_MARGIN_V)
    }

    /** Active destination mirrors the component's `bg-background text-foreground rounded-xl` row. */
    fun styleNavigationItems(view: NavigationBarView) {
        val context = view.context
        val secondary = ContextCompat.getColor(context, R.color.glass_secondary_text)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        view.itemIconTintList = ColorStateList(states,
            intArrayOf(ContextCompat.getColor(context, R.color.glass_on_active), secondary))
        view.itemTextColor = ColorStateList(states,
            intArrayOf(ContextCompat.getColor(context, R.color.glass_on_surface), secondary))
        view.itemRippleColor = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.glass_hover))
        view.itemActiveIndicatorColor = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.glass_active))
        val density = view.resources.displayMetrics.density
        view.itemActiveIndicatorShapeAppearance = ShapeAppearanceModel.builder()
            .setAllCornerSizes(LiquidGlassDrawable.MIN_RADIUS_DP * density).build()
        view.itemActiveIndicatorWidth = (56 * density).toInt()
    }

    /** Filter/assist chips: glass rows, and the checked one is the solid active row. */
    private fun styleChip(chip: Chip) {
        val context = chip.context
        val active = ContextCompat.getColor(context, R.color.glass_active)
        val onActive = ContextCompat.getColor(context, R.color.glass_on_active)
        val checked = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        chip.chipBackgroundColor = ColorStateList(checked, intArrayOf(active, materialColor(context, R.color.glass_pane)))
        chip.chipStrokeColor = ColorStateList(checked, intArrayOf(active, ContextCompat.getColor(context, R.color.glass_rim)))
        chip.chipStrokeWidth = chip.resources.displayMetrics.density
        chip.setTextColor(ColorStateList(checked, intArrayOf(onActive, chip.textColors.defaultColor)))
        chip.chipIconTint = ColorStateList(checked, intArrayOf(onActive, chip.chipIconTint?.defaultColor ?: chip.textColors.defaultColor))
        chip.checkedIconTint = ColorStateList.valueOf(onActive)
        chip.rippleColor = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.glass_hover))
        chip.shapeAppearanceModel = chip.shapeAppearanceModel.withCornerSize(RelativeCornerSize(.5f))
    }

    /**
     * Elevated/tonal buttons resolve to the translucent glass containers; they become glass rows and
     * lose their elevation, whose shadow would otherwise show through the clear face. Accent (opaque)
     * and text/outlined (transparent) buttons keep their look.
     */
    private fun styleButton(button: MaterialButton, container: Int) {
        // The enabled colour decides: accent buttons carry a translucent *disabled* default.
        val tints = button.backgroundTintList ?: return
        val tint = tints.getColorForState(intArrayOf(android.R.attr.state_enabled), tints.defaultColor)
        if (tint != container && Color.alpha(tint) !in 1..254) return
        styleGlassButton(button)
    }

    fun styleGlassButton(button: MaterialButton) {
        button.backgroundTintList = ColorStateList.valueOf(materialColor(button.context, R.color.glass_pane))
        button.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(button.context, R.color.glass_rim))
        button.strokeWidth = button.resources.displayMetrics.density.toInt().coerceAtLeast(1)
        button.rippleColor = ColorStateList.valueOf(ContextCompat.getColor(button.context, R.color.glass_hover))
        button.elevation = 0f
        button.stateListAnimator = null
    }

    private const val BAR_RADIUS = 24f
    private const val PILL_RADIUS = 100f
    private const val NAVIGATION_RADIUS = 28f
    private const val CONTROL_MARGIN_H = 12f
    private const val BAR_MARGIN_H = 10f
    private const val BAR_MARGIN_V = 4f

    internal fun cardMaterial(view: View, radiusPx: Float) =
        LiquidGlassDrawable(view, radiusPx / view.resources.displayMetrics.density)

    /** The window compositor supplies the background behind a dialog's outer glass surface. */
    internal fun isWindowSurface(view: View) =
        view.id == com.google.android.material.R.id.design_bottom_sheet || view === view.rootView

    /** Sheets sample their own content; the outer pane uses compositor blur behind the window. */
    internal fun backdropFor(view: View): GlassBackdrop {
        var ancestor: View? = view
        var sheet: View? = null
        while (ancestor != null) {
            if (ancestor.id == com.google.android.material.R.id.design_bottom_sheet) {
                sheet = ancestor
                break
            }
            ancestor = ancestor.parent as? View
        }
        val top = view.rootView
        val root = sheet ?: top.findViewById<View>(android.R.id.content) ?: top
        (root.getTag(R.id.liquid_glass_backdrop) as? GlassBackdrop)?.let { return it }
        return GlassBackdrop(root).also { root.setTag(R.id.liquid_glass_backdrop, it) }
    }

    private fun findActivity(context: Context): Activity? {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            if (current.baseContext === current) break
            current = current.baseContext
        }
        return current as? Activity
    }

    /** Supported compositor blur works behind a dialog; the native material never blurs its text. */
    fun configureDialog(window: Window?) {
        if (window == null || !PreferenceUtil.isLiquidGlass) return
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        val navigationColor = ContextCompat.getColor(window.context, R.color.glass_background)
        window.navigationBarColor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Color.TRANSPARENT
        } else navigationColor
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars =
            ColorUtils.calculateLuminance(navigationColor) > 0.5
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        window.setDimAmount(.28f)
        val sheet = window.decorView.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        if (sheet != null) {
            styleSheetSurface(sheet)
            applySurfaces(sheet)
            restoreSheetAfterLayout(sheet, window.decorView)
        } else {
            window.setBackgroundDrawable(LiquidGlassDrawable(window.decorView, 28f, strong = true))
            applySurfaces(window.decorView)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) configureBlur(window)
    }

    private fun enclosingSheet(view: View): View? {
        var ancestor: View? = view
        while (ancestor != null) {
            if (ancestor.id == com.google.android.material.R.id.design_bottom_sheet) return ancestor
            ancestor = ancestor.parent as? View
        }
        return null
    }

    /** Full pages have one continuous backdrop; partial sheets retain their rounded pane. */
    internal fun styleSheetSurface(sheet: View) {
        if (sheet is ViewGroup && sheet.layoutParams.height == ViewGroup.LayoutParams.MATCH_PARENT) {
            val content = sheet.getChildAt(0)
            val ambient = (content?.background as? GlassAmbientDrawable) ?:
                (sheet.getTag(R.id.liquid_glass_sheet_ambient) as? GlassAmbientDrawable)
            if (ambient != null) {
                ambient.useAsWindowSurface(materialColor(sheet.context, R.color.glass_control))
                ambient.inheritArtworkFromWindow()
                // Material scales/translates the sheet during predictive back. Painting the
                // window-wide backdrop there creates a shrinking rectangle over the activity.
                // Its stationary content host includes all system insets and does not transform.
                val host = sheet.rootView.findViewById<View>(android.R.id.content)
                moveSheetAmbient(sheet, host, ambient)
                return
            }
        }
        installPane(sheet, 28f, strong = true)
    }

    internal fun moveSheetAmbient(sheet: ViewGroup, host: View?, ambient: GlassAmbientDrawable) {
        sheet.setTag(R.id.liquid_glass_sheet_ambient, ambient)
        val content = sheet.getChildAt(0)
        if (content?.background === ambient) content.background = null
        sheet.backgroundTintList = null
        sheet.clipToOutline = false
        if (host != null && host !== sheet) {
            host.backgroundTintList = null
            if (host.background !== ambient) host.background = ambient
            sheet.background = null
        } else if (sheet.background !== ambient) sheet.background = ambient
    }

    /** onShow can change WRAP_CONTENT to MATCH_PARENT after an already completed first layout. */
    internal fun restoreSheetAfterLayout(sheet: View, decor: View, restore: (View) -> Unit = { view ->
        if (PreferenceUtil.isLiquidGlass) {
            val previous = view.background
            styleSheetSurface(view)
            if (view.background !== previous) invalidateBackdrop(view)
        }
    }) {
        if (decor.getTag(R.id.liquid_glass_sheet_layout_listener) != null) return
        val layout = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (decor.isAttachedToWindow && view.isAttachedToWindow) restore(view)
        }
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                sheet.removeOnLayoutChangeListener(layout)
                if (view.getTag(R.id.liquid_glass_sheet_layout_listener) === this) {
                    view.setTag(R.id.liquid_glass_sheet_layout_listener, null)
                }
                view.removeOnAttachStateChangeListener(this)
            }
        }
        decor.setTag(R.id.liquid_glass_sheet_layout_listener, attachment)
        decor.addOnAttachStateChangeListener(attachment)
        sheet.addOnLayoutChangeListener(layout)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun configureBlur(window: Window) {
        val decor = window.decorView
        val existing = decor.getTag(R.id.liquid_glass_window_listener) as? View.OnAttachStateChangeListener
        if (existing != null) {
            if (decor.isAttachedToWindow) existing.onViewAttachedToWindow(decor)
            return
        }
        val manager = window.windowManager
        var registered = false
        val listener = Consumer<Boolean> { enabled ->
            if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply {
                blurBehindRadius = if (enabled) (12 * decor.resources.displayMetrics.density).toInt() else 0
                dimAmount = if (enabled) .14f else .28f
            }
            invalidateBackdrop(decor)
        }
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                if (!registered) {
                    // Registration delivers the current state immediately.
                    manager.addCrossWindowBlurEnabledListener(listener)
                    registered = true
                } else listener.accept(manager.isCrossWindowBlurEnabled)
            }
            override fun onViewDetachedFromWindow(view: View) {
                if (registered) manager.removeCrossWindowBlurEnabledListener(listener)
                registered = false
                // A dialog can reuse its decor after dismissal. Keep its attachment hook
                // so the same window resumes observing system blur on its next show.
            }
        }
        decor.setTag(R.id.liquid_glass_window_listener, attachment)
        decor.addOnAttachStateChangeListener(attachment)
        if (decor.isAttachedToWindow) attachment.onViewAttachedToWindow(decor)
        else listener.accept(manager.isCrossWindowBlurEnabled)
    }
}
