package com.potflix.presentation.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

@Composable
fun PousheBackdrop(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    Color(0xFF101827),
                    Color(0xFF20243A),
                    Color(0xFF252039),
                    Color(0xFF111B2B)
                ),
                start = Offset.Zero,
                end = Offset(size.width, size.height)
            )
        )

        // Soft ambient color blooms behind the glass surfaces.
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x777C5CFA), Color(0x227C5CFA), Color.Transparent),
                center = Offset(size.width * 0.08f, size.height * 0.16f),
                radius = size.maxDimension * 0.72f
            ),
            radius = size.maxDimension * 0.72f,
            center = Offset(size.width * 0.08f, size.height * 0.16f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x66F04F91), Color(0x22F04F91), Color.Transparent),
                center = Offset(size.width * 0.98f, size.height * 0.62f),
                radius = size.maxDimension * 0.64f
            ),
            radius = size.maxDimension * 0.64f,
            center = Offset(size.width * 0.98f, size.height * 0.62f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x5538BDF8), Color.Transparent),
                center = Offset(size.width * 0.48f, size.height * 1.02f),
                radius = size.maxDimension * 0.48f
            ),
            radius = size.maxDimension * 0.48f,
            center = Offset(size.width * 0.48f, size.height * 1.02f)
        )

        // Subtle translucent glass planes add depth without obscuring content.
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0x1EFFFFFF), Color(0x06FFFFFF), Color(0x12B9A7FF)),
                start = Offset(size.width * 0.08f, size.height * 0.18f),
                end = Offset(size.width * 0.82f, size.height * 0.62f)
            ),
            topLeft = Offset(size.width * 0.56f, size.height * 0.12f),
            size = Size(size.width * 0.62f, size.height * 0.24f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(44f, 44f)
        )
        drawRoundRect(
            color = Color(0x0DFFFFFF),
            topLeft = Offset(-size.width * 0.18f, size.height * 0.66f),
            size = Size(size.width * 0.72f, size.height * 0.22f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(48f, 48f)
        )
        drawRoundRect(
            color = Color(0x24FFFFFF),
            topLeft = Offset(size.width * 0.56f, size.height * 0.12f),
            size = Size(size.width * 0.62f, size.height * 0.24f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(44f, 44f),
            style = Stroke(width = 1.dp.toPx())
        )
    }
}
