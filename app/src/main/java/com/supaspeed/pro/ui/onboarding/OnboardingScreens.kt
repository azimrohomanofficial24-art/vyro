package com.supaspeed.pro.ui.onboarding

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.supaspeed.pro.R
import com.supaspeed.pro.ui.components.VyroPrimaryButton
import com.supaspeed.pro.ui.settings.installedVersionName
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText
import kotlinx.coroutines.delay

/** Splash (design 01): VYRO logo centred on black, brief, then onward.
 *  Shown on every launch; onboarding follows only on first run. */
@Composable
fun SplashScreen(onFinished: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        delay(1_200)
        onFinished()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(VyroBackground),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                painter = painterResource(R.drawable.vyro_logo),
                contentDescription = "VYRO",
                // Logo is a WIDE banner (120dp x 36dp, aspect 10:3). A square
                // Modifier.size() squashes it — keep the aspect with width+height.
                modifier = Modifier.width(200.dp).height(60.dp),
            )
            Spacer(Modifier.height(16.dp))
            Text(
                "VYRO",
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Black,
                color = VyroText,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Download • Watch Offline",
                style = MaterialTheme.typography.bodyLarge,
                color = VyroMuted,
            )
            Spacer(Modifier.height(48.dp))
            CircularProgressIndicator(color = VyroRed)
        }
        Text(
            "v${installedVersionName(context)}",
            style = MaterialTheme.typography.bodySmall,
            color = VyroMuted,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 32.dp),
        )
    }
}

private data class OnboardingPage(
    val icon: ImageVector,
    val title: String,
    val body: String,
)

/** Onboarding (design 02–04): Discover / Download / Offline. Illustration
 *  is built from shapes + icons — no design PNG is ever embedded. */
@Composable
fun OnboardingScreen(onFinished: () -> Unit) {
    val pages = listOf(
        OnboardingPage(
            icon = Icons.Filled.Search,
            title = "Discover videos",
            body = "Search YouTube, Instagram, Facebook, TikTok, Twitter/X and " +
                "Dailymotion — or paste any video link to download it.",
        ),
        OnboardingPage(
            icon = Icons.Filled.Download,
            title = "Download in HD",
            body = "Pick 4K, 1080p, 720p, 480p, 360p or audio only. Parallel " +
                "multi-chunk downloads with pause and resume — and no ads, ever.",
        ),
        OnboardingPage(
            icon = Icons.Filled.FolderOff,
            title = "Watch offline",
            body = "Everything saves to Downloads/VYRO on your phone, so it " +
                "plays without internet and shows up in your gallery.",
        ),
    )
    var page by remember { mutableIntStateOf(0) }
    val last = page == pages.lastIndex

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VyroBackground)
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onFinished) {
                Text("Skip", color = VyroMuted, style = MaterialTheme.typography.bodyLarge)
            }
        }
        Spacer(Modifier.height(48.dp))
        Box(
            modifier = Modifier
                .size(180.dp)
                .clip(CircleShape)
                .background(VyroSurface),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(120.dp)
                    .clip(CircleShape)
                    .background(VyroRed.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    pages[page].icon,
                    contentDescription = null,
                    tint = VyroRed,
                    modifier = Modifier.size(56.dp),
                )
            }
        }
        Spacer(Modifier.height(48.dp))
        Text(
            pages[page].title,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = VyroText,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            pages[page].body,
            style = MaterialTheme.typography.bodyLarge,
            color = VyroMuted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pages.indices.forEach { i ->
                Box(
                    modifier = Modifier
                        .size(width = if (i == page) 28.dp else 8.dp, height = 8.dp)
                        .clip(CircleShape)
                        .background(if (i == page) VyroRed else VyroSurface),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        VyroPrimaryButton(
            text = if (last) "Start downloading" else "Next",
            onClick = { if (last) onFinished() else page++ },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
    }
}
