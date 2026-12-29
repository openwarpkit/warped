package org.openwarpkit.warped

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.compose.ui.graphics.toArgb
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.ui.Meteor
import org.openwarpkit.warped.ui.MeteorInk

@RunWith(AndroidJUnit4::class)
class MeteorIconTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun launcherUsesMeteorColorsAndASeparateTintableSilhouette() {
        val launcher =
            context.packageManager.getApplicationIcon(context.packageName) as AdaptiveIconDrawable
        assertEquals(Meteor.toArgb(), context.getColor(R.color.warped_meteor))
        assertEquals(MeteorInk.toArgb(), context.getColor(R.color.warped_icon_background))
        val foreground = launcher.foreground.pixels()
        assertTrue(foreground.any { it == Meteor.toArgb() })
        assertTrue(foreground.any { it == Color.WHITE })
        assertTrue(launcher.background.pixels().all { it == MeteorInk.toArgb() })
        if (Build.VERSION.SDK_INT >= 33) {
            val mask = checkNotNull(launcher.monochrome).mutate()
            val testColor = Color.rgb(70, 119, 94)
            mask.setTint(testColor)
            val pixels = mask.pixels()
            assertTrue(pixels.count { it == testColor } > pixels.size / 100)
            assertTrue(pixels.any { Color.alpha(it) == 0 })
            assertTrue(pixels.none { it == Meteor.toArgb() || it == Color.WHITE })
        }
    }

    private fun Drawable.pixels(): IntArray {
        val size = 216
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        setBounds(0, 0, size, size)
        draw(Canvas(bitmap))
        return IntArray(size * size).also {
            bitmap.getPixels(it, 0, size, 0, 0, size, size)
            bitmap.recycle()
        }
    }
}
