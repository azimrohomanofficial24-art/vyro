package com.supaspeed.pro.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.supaspeed.pro.ui.theme.VyroBorder
import com.supaspeed.pro.ui.theme.VyroElevated
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface

/**
 * VYRO shared components. Built on the Vyro* design tokens only
 * (never the legacy Supaspeed* aliases).
 */

/** Primary action button — red #E50914, white bold text, 12dp corners, min 48dp tall. */
@Composable
fun VyroPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = VyroRed,
            contentColor = Color.White,
            disabledContainerColor = VyroElevated,
            disabledContentColor = VyroMuted,
        ),
    ) {
        Text(text = text, fontWeight = FontWeight.Bold, color = Color.White)
    }
}

/** Secondary action button — transparent with a VyroBorder outline, white text. */
@Composable
fun VyroOutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, VyroBorder),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = Color.White,
        ),
    ) {
        Text(text = text, fontWeight = FontWeight.SemiBold, color = Color.White)
    }
}

/** Standard card — surface #141414, 1dp VyroBorder, 16dp corners, 16dp padding. */
@Composable
fun VyroCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = VyroSurface,
        border = BorderStroke(1.dp, VyroBorder),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            content()
        }
    }
}
