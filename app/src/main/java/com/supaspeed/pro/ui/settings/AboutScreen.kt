package com.supaspeed.pro.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.align
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.supaspeed.pro.R
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroText

/** About screen — real installed version, no fake update server. */
@Composable
fun AboutScreen() {
    val context = LocalContext.current
    Column(
        modifier = Modifier.fillMaxSize().background(VyroBackground).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(32.dp))
        Image(
            painter = painterResource(R.drawable.vyro_logo),
            contentDescription = "VYRO",
            modifier = Modifier.size(96.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "VYRO",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Black,
            color = VyroText,
        )
        Text(
            "Version ${installedVersionName(context)}",
            style = MaterialTheme.typography.bodyMedium, color = VyroMuted,
        )
        Spacer(Modifier.height(24.dp))
        Text(
            "Fast video downloader with a built-in browser and custom player. " +
                "Download public videos from YouTube, Instagram, Facebook, TikTok, " +
                "Twitter/X and Dailymotion — with parallel multi-chunk downloads, " +
                "pause and resume, and no ads.",
            style = MaterialTheme.typography.bodyMedium, color = VyroText,
            modifier = Modifier.align(Alignment.Start),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "Only download content you own or are allowed to download. " +
                "DRM-protected and paywalled content is not supported.",
            style = MaterialTheme.typography.bodySmall, color = VyroMuted,
            modifier = Modifier.align(Alignment.Start),
        )
    }
}
