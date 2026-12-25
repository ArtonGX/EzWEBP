package com.artongx.ezwebp.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.artongx.ezwebp.core.ChangelogSection
import com.artongx.ezwebp.ui.theme.EzTheme

@Composable
fun WhatsNewDialog(
    section: ChangelogSection,
    onDismiss: () -> Unit,
) {
    val ez = EzTheme.colors
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(ez.surface)
                .border(1.dp, ez.borderStrong, RoundedCornerShape(18.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(ez.successBg)
                        .border(1.dp, ez.successBorder, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "v${section.version}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ez.success,
                    )
                }
                Text(
                    text = section.title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ez.ink,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                section.bullets.take(8).forEach { bullet ->
                    val parts = bullet.split(":", limit = 2)
                    val cleanLead = parts.getOrNull(0)?.replace("**", "")?.trim().orEmpty()
                    val cleanBody = parts.getOrNull(1)?.replace("**", "")?.trim()
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .clip(CircleShape)
                                .background(ez.fresh)
                                .padding(3.dp),
                        )
                        Column {
                            Text(
                                text = cleanLead,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ez.ink,
                            )
                            if (!cleanBody.isNullOrBlank()) {
                                Text(
                                    text = cleanBody,
                                    fontSize = 12.5.sp,
                                    lineHeight = 17.sp,
                                    color = ez.inkSecondary,
                                )
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(ez.primary)
                    .clickable(onClick = onDismiss)
                    .padding(vertical = 11.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Got it",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ez.primaryInk,
                )
            }
        }
    }
}
