package app.medley.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.medley.resources.Res
import app.medley.resources.bricolage_extrabold
import app.medley.resources.bricolage_semibold
import org.jetbrains.compose.resources.Font

/**
 * The look comes from a picture editor's desk: a neutral light table, contact sheets on black film,
 * and a wax pencil that rings the chosen frames. Greys are neutral on purpose so photos keep their
 * colour. The pencil red marks chosen pictures and nothing else.
 */
@Immutable
class Desk(val table: Color, val panel: Color, val ink: Color, val quiet: Color, val line: Color, val film: Color, val pencil: Color)

private val Day = Desk(table = Color(0xFFE4E9EC), panel = Color(0xFFFFFFFF), ink = Color(0xFF1C2328), quiet = Color(0xFF55616A), line = Color(0xFFC5CED4), film = Color(0xFF171B1E), pencil = Color(0xFFF03A2B))
private val Night = Desk(table = Color(0xFF262C31), panel = Color(0xFF323A40), ink = Color(0xFFF1F4F6), quiet = Color(0xFFAEB9C0), line = Color(0xFF4A555D), film = Color(0xFF121517), pencil = Color(0xFFFF5141))

val LocalDesk = staticCompositionLocalOf { Day }

@Composable
fun displayFamily() = FontFamily(Font(Res.font.bricolage_semibold, FontWeight.SemiBold), Font(Res.font.bricolage_extrabold, FontWeight.ExtraBold))

@Composable
fun MedleyTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val d = if (dark) Night else Day
    val family = displayFamily()
    val scheme = if (dark) darkColorScheme(primary = d.ink, onPrimary = d.table, surface = d.panel, onSurface = d.ink, background = d.table, onBackground = d.ink,
        surfaceContainer = d.panel, surfaceContainerLow = d.panel, surfaceContainerHigh = d.panel, surfaceContainerHighest = d.table, onSurfaceVariant = d.quiet, outline = d.line, outlineVariant = d.line)
    else lightColorScheme(primary = d.ink, onPrimary = d.panel, surface = d.panel, onSurface = d.ink, background = d.table, onBackground = d.ink,
        surfaceContainer = d.panel, surfaceContainerLow = d.panel, surfaceContainerHigh = d.panel, surfaceContainerHighest = d.table, onSurfaceVariant = d.quiet, outline = d.line, outlineVariant = d.line)
    // Body text stays in the system face, which feels native on both platforms.
    val type = Typography(
        displaySmall = TextStyle(fontFamily = family, fontWeight = FontWeight.ExtraBold, fontSize = 40.sp, lineHeight = 41.sp, letterSpacing = (-1).sp),
        titleLarge = TextStyle(fontFamily = family, fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, lineHeight = 26.sp, letterSpacing = (-0.3).sp),
        titleMedium = TextStyle(fontFamily = family, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
        labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
        labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp),
    )
    CompositionLocalProvider(LocalDesk provides d) {
        MaterialTheme(colorScheme = scheme, typography = type, content = content)
    }
}

val ButtonCorner = 10.dp
val ButtonShape = RoundedCornerShape(ButtonCorner)
