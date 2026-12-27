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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.artongx.ezwebp.core.DiscordTier
import com.artongx.ezwebp.ui.theme.EzTheme

@Composable
fun DiscordTierDialog(
    initialTier: DiscordTier = DiscordTier.FREE,
    onConfirm: (DiscordTier) -> Unit,
) {
    val ez = EzTheme.colors
    var selected by remember { mutableStateOf(initialTier) }
    val orderedTiers = listOf(
        DiscordTier.FREE,
        DiscordTier.NITRO_BASIC,
        DiscordTier.NITRO,
        DiscordTier.NONE,
    )

    Dialog(onDismissRequest = { onConfirm(DiscordTier.NONE) }) {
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
                EzWebpLogoMark(size = 24.dp)
                Text(
                    text = "Discord upload limit",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ez.ink,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(ez.freshBg)
                        .border(1.dp, ez.freshBorder, RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "Setup",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ez.fresh,
                    )
                }
            }

            Text(
                text = "Do you have Discord Nitro? EzWEBP will automatically find the best settings to fit under your limit — or turn it off anytime.",
                fontSize = 12.5.sp,
                lineHeight = 17.5.sp,
                color = ez.inkSecondary,
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                orderedTiers.forEach { tier ->
                    val isSelected = selected == tier
                    val isOff = tier == DiscordTier.NONE
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) ez.freshBg else ez.bg)
                            .border(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) ez.fresh else ez.border,
                                shape = RoundedCornerShape(12.dp),
                            )
                            .clickable { selected = tier }
                            .padding(horizontal = 13.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = if (tier == DiscordTier.FREE) "Non-Nitro (Free)" else tier.label,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ez.ink,
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(
                                        when {
                                            isOff -> ez.surfaceSubtle
                                            isSelected -> ez.freshBg
                                            else -> ez.warningBg
                                        },
                                    )
                                    .border(
                                        1.dp,
                                        when {
                                            isOff -> ez.border
                                            isSelected -> ez.freshBorder
                                            else -> ez.warningBorder
                                        },
                                        RoundedCornerShape(99.dp),
                                    )
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = tier.limitLabel,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = when {
                                        isOff -> ez.muted
                                        isSelected -> ez.fresh
                                        else -> ez.warning
                                    },
                                )
                            }
                        }
                        Text(
                            text = tier.description,
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                            color = ez.muted,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onConfirm(DiscordTier.NONE) }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = "No limit",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = ez.muted,
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(ez.primary)
                        .clickable { onConfirm(selected) }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Continue",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ez.primaryInk,
                    )
                }
            }
        }
    }
}
