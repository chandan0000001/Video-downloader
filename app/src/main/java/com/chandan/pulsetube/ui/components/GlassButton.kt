package com.chandan.pulsetube.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.chandan.pulsetube.ui.theme.PulseColors

@Composable
fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    outlined: Boolean = false,
    shape: Shape = RoundedCornerShape(14.dp),
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    val tint = if (outlined) PulseColors.Primary.copy(alpha = 0.09f) else colors.containerColor.copy(alpha = 0.26f)
    val fill = remember(tint, enabled) {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = if (enabled) 0.20f else 0.06f),
            0.45f to if (enabled) tint else Color.White.copy(alpha = 0.035f),
            1f to if (enabled) tint.copy(alpha = tint.alpha * 0.45f) else Color.Transparent
        )
    }
    val rim = remember(enabled) {
        Brush.verticalGradient(
            listOf(Color.White.copy(alpha = if (enabled) 0.37f else 0.13f), Color.White.copy(alpha = 0.06f))
        )
    }
    Button(
        onClick = onClick,
        modifier = modifier.clip(shape).background(fill).border(border ?: BorderStroke(1.dp, rim), shape),
        enabled = enabled,
        shape = shape,
        colors = colors.copy(
            containerColor = Color.Transparent,
            disabledContainerColor = Color.Transparent,
            contentColor = PulseColors.OnSurface,
            disabledContentColor = PulseColors.OnSurfaceVariant
        ),
        contentPadding = contentPadding,
        content = content
    )
}
