package com.supaspeed.pro.ui.theme

import androidx.compose.ui.graphics.Color

// VYRO design tokens — dark Netflix-style palette.
val VyroRed = Color(0xFFE50914)
val VyroRedGlow = Color(0xFFF6121D)
val VyroDeepRed = Color(0xFF831010)
val VyroBackground = Color(0xFF080808)
val VyroSurface = Color(0xFF141414)
val VyroElevated = Color(0xFF202020)
val VyroBorder = Color(0xFF292929)
val VyroText = Color(0xFFFFFFFF)
val VyroMuted = Color(0xFFA5A5A5)
val VyroSuccess = Color(0xFF35C77A)
val VyroWarning = Color(0xFFFFB547)
val VyroError = Color(0xFFFF4D4D)

// Legacy Supaspeed* aliases — kept so existing code still compiles.
// They point at the closest VYRO token; new code should use the Vyro* names.
val SupaspeedPink = VyroRed
val SupaspeedPurple = VyroRedGlow
val SupaspeedBackground = VyroBackground
val SupaspeedNavy = VyroBackground
val SupaspeedText = VyroText
val SupaspeedMuted = VyroMuted
val SupaspeedLavender = VyroElevated
val SupaspeedSuccess = VyroSuccess
val SupaspeedWarning = VyroWarning
val SupaspeedError = VyroError
