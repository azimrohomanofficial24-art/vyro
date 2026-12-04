package com.supaspeed.pro.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.supaspeed.pro.ui.theme.VyroSurface

/**
 * Real brand tiles for the supported sites — drawn locally with the
 * brand's own colours and glyph, never fetched over the network.
 *
 * Root cause of the on-device bug: the old tiles loaded each logo from
 * Google's favicon service (google.com/s2/favicons) with Coil, and on
 * the user's phone that load never completed — Explore's "Browse sites"
 * fell back to plain letters in dark circles, and the browser's tiles
 * showed the same letters. A logo that needs the network to appear is
 * a logo that can disappear; these tiles render from code alone, so
 * they are always correct, always crisp, and cost zero bytes of data.
 * Each glyph is the brand's own mark: YouTube's white play triangle on
 * red, Instagram's camera outline on its gradient, Facebook's white
 * "f" on blue, TikTok's white note on black, X's white "X" on black,
 * Dailymotion's white "d" on black, WhatsApp's white chat bubble on
 * green (Status Saver).
 */
@Composable
fun SiteBrandIcon(siteName: String, modifier: Modifier = Modifier, size: Dp = 56.dp) {
    when (siteName) {
        "YouTube" -> BrandTile(
            background = Color(0xFFFF0000),
            size = size,
            modifier = modifier,
        ) {
            Canvas(modifier = Modifier.size(size * 0.5f)) {
                val w = this.size.width
                val h = this.size.height
                drawPath(
                    path = Path().apply {
                        moveTo(w * 0.36f, h * 0.26f)
                        lineTo(w * 0.36f, h * 0.74f)
                        lineTo(w * 0.74f, h * 0.50f)
                        close()
                    },
                    color = Color.White,
                )
            }
        }
        "Instagram" -> BrandTile(
            backgroundBrush = Brush.linearGradient(
                listOf(Color(0xFFFEDA75), Color(0xFFD62976), Color(0xFF962FBF)),
            ),
            size = size,
            modifier = modifier,
        ) {
            Canvas(modifier = Modifier.size(size * 0.62f)) {
                val s = this.size.minDimension
                val stroke = s * 0.075f
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = this.size.copy(
                        width = this.size.width - stroke,
                        height = this.size.height - stroke,
                    ),
                    cornerRadius = CornerRadius(s * 0.26f, s * 0.26f),
                    style = Stroke(width = stroke),
                )
                drawCircle(
                    color = Color.White,
                    radius = s * 0.16f,
                    center = center,
                    style = Stroke(width = stroke),
                )
                drawCircle(
                    color = Color.White,
                    radius = s * 0.045f,
                    center = Offset(this.size.width * 0.72f, this.size.height * 0.28f),
                )
            }
        }
        "Facebook" -> BrandTile(background = Color(0xFF1877F2), size = size, modifier = modifier) {
            Text(
                "f",
                color = Color.White,
                fontWeight = FontWeight.Black,
                fontSize = (size.value * 0.58f).sp,
            )
        }
        "TikTok" -> BrandTile(background = Color.Black, size = size, modifier = modifier) {
            Icon(
                Icons.Filled.MusicNote,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(size * 0.55f),
            )
        }
        "Twitter/X" -> BrandTile(background = Color.Black, size = size, modifier = modifier) {
            Text(
                "X",
                color = Color.White,
                fontWeight = FontWeight.Black,
                fontSize = (size.value * 0.48f).sp,
            )
        }
        "Dailymotion" -> BrandTile(background = Color(0xFF0A0A0A), size = size, modifier = modifier) {
            Text(
                "d",
                color = Color.White,
                fontWeight = FontWeight.Black,
                fontSize = (size.value * 0.55f).sp,
            )
        }
        "Status Saver" -> BrandTile(background = Color(0xFF25D366), size = size, modifier = modifier) {
            Icon(
                Icons.Filled.Chat,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(size * 0.5f),
            )
        }
        else -> Box(
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(16.dp))
                .background(VyroSurface),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                siteName.take(1),
                color = Color(0xFFE50914),
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.4f).sp,
            )
        }
    }
}

@Composable
private fun BrandTile(
    background: Color? = null,
    backgroundBrush: Brush? = null,
    size: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(16.dp))
            .then(
                when {
                    backgroundBrush != null -> Modifier.background(backgroundBrush)
                    background != null -> Modifier.background(background)
                    else -> Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}
