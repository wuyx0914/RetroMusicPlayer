package code.name.monkey.retromusic.views

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.util.TypedValue
import android.view.LayoutInflater
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import androidx.core.view.updateLayoutParams
import code.name.monkey.appthemehelper.common.ATHToolbarActivity
import code.name.monkey.appthemehelper.util.TintHelper
import code.name.monkey.appthemehelper.util.ToolbarContentTintHelper
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.CollapsingAppbarLayoutBinding
import code.name.monkey.retromusic.databinding.SimpleAppbarLayoutBinding
import code.name.monkey.retromusic.extensions.showToast
import code.name.monkey.retromusic.util.PreferenceUtil
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_NO_SCROLL
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.shape.MaterialShapeDrawable
import dev.chrisbanes.insetter.applyInsetter

class TopAppBarLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = -1,
) : AppBarLayout(context, attrs, defStyleAttr) {
    private var simpleAppbarBinding: SimpleAppbarLayoutBinding? = null
    private var collapsingAppbarBinding: CollapsingAppbarLayoutBinding? = null

    val mode: AppBarMode = PreferenceUtil.appBarMode

    init {
        if (mode == AppBarMode.COLLAPSING) {
            collapsingAppbarBinding =
                CollapsingAppbarLayoutBinding.inflate(LayoutInflater.from(context), this, true)
            val isLandscape =
                context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            if (isLandscape) {
                fitsSystemWindows = false
            }

        } else {
            simpleAppbarBinding =
                SimpleAppbarLayoutBinding.inflate(LayoutInflater.from(context), this, true)
            simpleAppbarBinding?.root?.applyInsetter {
                type(navigationBars = true) {
                    padding(horizontal = true)
                }
            }
            statusBarForeground = MaterialShapeDrawable.createWithElevationOverlay(context)
        }
    }

    fun pinWhenScrolled() {
        simpleAppbarBinding?.root?.updateLayoutParams<LayoutParams> {
            scrollFlags = SCROLL_FLAG_NO_SCROLL
        }
    }

    val toolbar: MaterialToolbar
        get() = if (mode == AppBarMode.COLLAPSING) {
            collapsingAppbarBinding?.toolbar!!
        } else {
            simpleAppbarBinding?.toolbar!!
        }

    var title: CharSequence
        get() = if (mode == AppBarMode.COLLAPSING) {
            collapsingAppbarBinding?.collapsingToolbarLayout?.title.toString()
        } else {
            simpleAppbarBinding?.toolbar?.title.toString()
        }
        set(value) {
            if (mode == AppBarMode.COLLAPSING) {
                collapsingAppbarBinding?.collapsingToolbarLayout?.title = value
            } else {
                simpleAppbarBinding?.toolbar?.title = value
            }
        }

    /**
     * Puts the refresh icon beside the search icon, which is the toolbar's
     * navigation icon. The slot next in line is the toolbar's logo: a plain
     * child view would end up after the title instead. The toolbar exposes no
     * view for its logo, so it is looked up among the children to make it
     * clickable.
     */
    fun addRefreshButton(onRefresh: () -> Unit) {
        // The color the icons of a toolbar that is a support action bar get, so both match on any tab.
        val color = ToolbarContentTintHelper.toolbarContentColor(
            context, ATHToolbarActivity.getToolbarBackgroundColor(toolbar)
        )
        val description = context.getString(R.string.refresh_all_audio)
        toolbar.logo = TintHelper.createTintedDrawable(
            AppCompatResources.getDrawable(context, R.drawable.ic_refresh), color
        )
        toolbar.logoDescription = description
        toolbar.navigationIcon = TintHelper.createTintedDrawable(toolbar.navigationIcon, color)
        // Found by its description, which no other view in this toolbar carries.
        val logo = (0 until toolbar.childCount).map(toolbar::getChildAt)
            .firstOrNull { it.contentDescription == description } ?: return
        val padding = (12 * resources.displayMetrics.density).toInt()
        logo.setPadding(padding, padding, padding, padding)
        // The ripple comes from the theme's borderless style.
        logo.background = TypedValue().let {
            context.theme.resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, it, true
            )
            ContextCompat.getDrawable(context, it.resourceId)
        }
        logo.setOnClickListener {
            context.showToast(R.string.refresh_all_audio_started)
            onRefresh()
        }
    }

    enum class AppBarMode {
        COLLAPSING,
        SIMPLE
    }
}
