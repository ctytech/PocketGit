package com.pocketgit.host.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Swiss Minimalism: an off-white paper field, near-black ink, strict
 * typographic hierarchy, hairline rules and square corners. The only accent
 * is a signal red used sparingly for destructive actions and live state.
 */
val Paper = Color(0xFFF4F2EC)
val Ink = Color(0xFF111111)
val MutedInk = Color(0xFF6C6A64)
val Hairline = Color(0xFFD2CFC5)
val Signal = Color(0xFFD63A25)

private val SwissColors = lightColorScheme(
    primary = Ink, onPrimary = Paper, primaryContainer = Ink, onPrimaryContainer = Paper,
    secondary = MutedInk, onSecondary = Paper, background = Paper, onBackground = Ink,
    surface = Paper, onSurface = Ink, surfaceVariant = Color(0xFFE9E6DD), onSurfaceVariant = MutedInk,
    outline = Ink, outlineVariant = Hairline, error = Signal, onError = Paper,
)

private val SwissTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black,
        fontSize = 46.sp, lineHeight = 44.sp, letterSpacing = (-2.4).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black,
        fontSize = 36.sp, lineHeight = 35.sp, letterSpacing = (-1.6).sp,
    ),
    headlineLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 31.sp, letterSpacing = (-0.8).sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 26.sp, letterSpacing = (-0.4).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 24.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 21.sp),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 13.5.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 0.4.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.2.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 10.5.sp, letterSpacing = 1.3.sp),
)

@Composable
fun PocketGitTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = SwissColors, typography = SwissTypography, content = content)
}

enum class SwissButtonKind { Filled, Outline, Quiet, Danger }

@Composable
fun SwissButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, kind: SwissButtonKind = SwissButtonKind.Filled,
) {
    val shape = RoundedCornerShape(0.dp)
    val padding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)
    when (kind) {
        SwissButtonKind.Filled -> Button(
            onClick = onClick, modifier = modifier, enabled = enabled, shape = shape,
            contentPadding = padding,
            colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Paper),
        ) { Text(text, style = MaterialTheme.typography.labelLarge) }
        SwissButtonKind.Outline -> OutlinedButton(
            onClick = onClick, modifier = modifier, enabled = enabled, shape = shape,
            contentPadding = padding, border = BorderStroke(1.dp, if (enabled) Ink else Hairline),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink),
        ) { Text(text, style = MaterialTheme.typography.labelLarge) }
        SwissButtonKind.Quiet -> TextButton(
            onClick = onClick, modifier = modifier, enabled = enabled, contentPadding = PaddingValues(6.dp),
        ) { Text(text, style = MaterialTheme.typography.labelLarge) }
        SwissButtonKind.Danger -> OutlinedButton(
            onClick = onClick, modifier = modifier, enabled = enabled, shape = shape,
            contentPadding = padding, border = BorderStroke(1.dp, Signal),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Signal),
        ) { Text(text, style = MaterialTheme.typography.labelLarge) }
    }
}

@Composable
fun Rule(modifier: Modifier = Modifier) = HorizontalDivider(modifier = modifier, thickness = 1.dp, color = Hairline)

@Composable
fun Kicker(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), modifier = modifier, style = MaterialTheme.typography.labelSmall, color = MutedInk)
}

@Composable
fun PageTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier = modifier, style = MaterialTheme.typography.displayLarge)
}

@Composable
fun SectionTitle(number: String, title: String, subtitle: String? = null) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.Bottom) {
            Text(number.padStart(2, '0'), style = MaterialTheme.typography.labelMedium, color = MutedInk)
            Spacer(Modifier.width(12.dp))
            Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = Ink)
        }
        if (subtitle != null) {
            Spacer(Modifier.height(6.dp))
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MutedInk)
        }
    }
}

@Composable
fun SwissField(
    value: String, onValueChange: (String) -> Unit, label: String,
    modifier: Modifier = Modifier, placeholder: String = "", singleLine: Boolean = true,
    password: Boolean = false, enabled: Boolean = true, keyboardType: KeyboardType = KeyboardType.Text,
) {
    Column(modifier) {
        Kicker(label)
        Spacer(Modifier.height(6.dp))
        BasicTextField(
            value = value, onValueChange = onValueChange, enabled = enabled, singleLine = singleLine,
            minLines = if (singleLine) 1 else 3,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = if (enabled) Ink else MutedInk),
            cursorBrush = SolidColor(Ink),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboardType),
            modifier = Modifier.fillMaxWidth().background(Color.White).border(1.dp, if (enabled) Ink else Hairline)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = MutedInk.copy(alpha = 0.7f))
                    }
                    inner()
                }
            },
        )
    }
}

@Composable
fun SwissSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Switch(
        checked = checked, onCheckedChange = onCheckedChange, modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Paper, checkedTrackColor = Ink, checkedBorderColor = Ink,
            uncheckedThumbColor = MutedInk, uncheckedTrackColor = Paper, uncheckedBorderColor = MutedInk,
        ),
    )
}

@Composable
fun Metric(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(value, style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(2.dp))
        Kicker(label)
    }
}

@Composable
fun Notice(text: String, modifier: Modifier = Modifier, danger: Boolean = false) {
    Box(
        modifier = modifier.fillMaxWidth().background(if (danger) Color(0xFFFFE8E3) else Color.White)
            .border(1.dp, if (danger) Signal else Hairline).padding(14.dp)
    ) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = if (danger) Signal else Ink)
    }
}
