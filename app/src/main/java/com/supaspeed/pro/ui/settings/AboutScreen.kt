package com.supaspeed.pro.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.supaspeed.pro.R
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroText

/** About screen — real installed version, no fake update server. */
@Composable
fun AboutScreen() {
    val context = LocalContext.current
    Column(
        modifier = Modifier.fillMaxSize().background(VyroBackground)
            .verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(32.dp))
        Image(
            painter = painterResource(R.drawable.vyro_logo),
            contentDescription = "VYRO",
            // Logo is a WIDE banner (120dp x 36dp, aspect 10:3). A square
            // Modifier.size() squashes it — keep the aspect with width+height.
            modifier = Modifier.width(160.dp).height(48.dp),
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
        Spacer(Modifier.height(32.dp))
        // ---- About Developer ----
        Text(
            "About Developer",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = VyroText,
        )
        Spacer(Modifier.height(16.dp))
        Image(
            painter = painterResource(R.drawable.developer_photo),
            contentDescription = "Azim R",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(112.dp)
                .clip(CircleShape)
                .border(2.dp, VyroRed, CircleShape),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "Azim R",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = VyroText,
        )
        Text(
            "Developer & Owner",
            style = MaterialTheme.typography.bodyMedium, color = VyroMuted,
        )
    }
}
