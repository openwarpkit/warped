package org.openwarpkit.warped.ui

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.caverock.androidsvg.SVG
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.openwarpkit.warped.R
import org.openwarpkit.warped.model.ExitLocation

@Composable
internal fun ExitDetails(exit: ExitLocation?) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodySmall
    when (exit) {
        null ->
            Text(
                stringResource(R.string.warped_testing),
                style = style,
                color = colors.onSurfaceVariant,
            )
        ExitLocation.Unavailable -> Unit
        is ExitLocation.Known -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                exit.country?.let { code ->
                    Text(
                        stringResource(R.string.warped_country),
                        style = style,
                        color = colors.onSurfaceVariant,
                    )
                    CountryFlag(code, Modifier.testTag("exit-flag"))
                }
                exit.colo?.let { colo ->
                    Text(
                        stringResource(R.string.warped_colo),
                        style = style,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        colo,
                        style = style,
                        color = colors.onSurface,
                        modifier = Modifier.testTag("exit-colo"),
                    )
                }
            }
        }
    }
}

internal fun renderFlag(assets: AssetManager, country: String, height: Int): Bitmap {
    require(country.length == 2 && country.all { it in 'A'..'Z' })
    val picture =
        assets.open("flags/" + country.lowercase() + ".svg").use { SVG.getFromInputStream(it) }
    val bitmap = Bitmap.createBitmap(height * 4 / 3, height, Bitmap.Config.ARGB_8888)
    picture.renderToCanvas(Canvas(bitmap))
    return bitmap
}

@Composable
internal fun HandshakeValue(
    text: String,
    country: String?,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = text,
            style = style,
            color = color,
            maxLines = if (country.isNullOrBlank()) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (!country.isNullOrBlank()) {
            CountryFlag(country, Modifier.testTag("handshake-flag")) {
                Text(" • ", color = color, style = style, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun CountryFlag(
    code: String,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit = {},
) {
    val region = code.trim().uppercase()
    if (region.length != 2 || region.any { it !in 'A'..'Z' }) return
    val assets = LocalContext.current.assets
    val locale = LocalConfiguration.current.locales[0]
    val name =
        remember(region, locale) {
            Locale.Builder().setRegion(region).build().getDisplayCountry(locale).ifBlank { region }
        }
    val fontSize = MaterialTheme.typography.bodySmall.fontSize
    val size = with(LocalDensity.current) { fontSize.toDp() * 0.75f }
    val height = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(1) }
    val flag by
        key(region, height, assets) {
            produceState<Bitmap?>(null) {
                value =
                    withContext(Dispatchers.Default) {
                        runCatching { renderFlag(assets, region, height) }.getOrNull()
                    }
            }
        }
    val icon = flag ?: return
    val shape = RoundedCornerShape(1.dp)
    leading()
    Image(
        icon.asImageBitmap(),
        contentDescription = name,
        modifier =
            modifier
                .size(size * 4f / 3f, size)
                .clip(shape)
                .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, shape),
    )
}
