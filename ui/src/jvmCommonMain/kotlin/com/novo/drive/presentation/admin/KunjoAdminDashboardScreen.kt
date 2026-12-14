package com.novo.drive.presentation.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.novo.drive.core.network.CountryCount
import com.novo.drive.core.network.SupabaseRestClient
import com.novo.drive.core.network.UserCountSummary
import com.novo.drive.presentation.common.isBengaliUi
import com.novo.drive.presentation.components.craft.CraftBadge
import com.novo.drive.presentation.components.craft.CraftCard
import com.novo.drive.presentation.components.craft.CraftSectionHeader
import com.novo.drive.presentation.components.craft.CraftSizes
import com.novo.drive.presentation.components.craft.CraftSpacing
import com.novo.drive.presentation.theme.KunjoTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KunjoAdminDashboardScreen(
    onBack: () -> Unit
) {
    val palette = KunjoTheme.palette
    var counts by remember { mutableStateOf(UserCountSummary(0, 0, 0, isUnavailable = true)) }
    var topCountries by remember { mutableStateOf<List<CountryCount>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val isBn = isBengaliUi()

    fun refresh() {
        scope.launch {
            isLoading = true
            try {
                counts = SupabaseRestClient.fetchUserCounts()
                topCountries = SupabaseRestClient.fetchTopCountries()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                counts = UserCountSummary(0, 0, 0, isUnavailable = true)
            } finally {
                isLoading = false
            }
        }
    }

    LaunchedEffect(Unit) {
        refresh()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CraftSpacing.Xs)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = palette.accentPrimary,
                            modifier = Modifier.size(CraftSizes.IconMd)
                        )
                        Text(
                            text = if (isBn) "অ্যাডমিন টেলিমেট্রি" else "Admin Insights & Telemetry",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { refresh() }, enabled = !isLoading) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = palette.accentPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh",
                                tint = palette.accentPrimary
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 840.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = CraftSpacing.Lg, vertical = CraftSpacing.Md),
                verticalArrangement = Arrangement.spacedBy(CraftSpacing.Md)
            ) {
                CraftSectionHeader(
                    title = if (isBn) "লাইভ অ্যাকাউন্ট ট্র্যাকিং" else "Live Account Tracking"
                )

                CraftCard(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(CraftSpacing.Lg)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CraftSpacing.Md)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = palette.accentPrimary.copy(alpha = 0.14f),
                            border = BorderStroke(CraftSizes.Hairline, palette.accentPrimary.copy(alpha = 0.28f)),
                            modifier = Modifier.size(52.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Analytics,
                                    contentDescription = null,
                                    tint = palette.accentPrimary,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isBn) "মোট ইউনিক অ্যাকাউন্ট" else "Total Unique Accounts",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = if (counts.isUnavailable) {
                                    if (isBn) "সার্ভার অসংযুক্ত" else "Server Unavailable"
                                } else {
                                    if (isBn) "${counts.totalUsers} জন" else "${counts.totalUsers} users"
                                },
                                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(Modifier.height(CraftSpacing.Xxs))
                            Text(
                                text = if (counts.isUnavailable) {
                                    if (isBn) {
                                        "Supabase কনফিগার বা ইন্টারনেট সংযোগ যাচাই করুন"
                                    } else {
                                        "Check Supabase configuration or internet connection"
                                    }
                                } else {
                                    if (isBn) {
                                        "লাইভ সার্ভার থেকে প্রাপ্ত"
                                    } else {
                                        "Synced from live server"
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (counts.isUnavailable) MaterialTheme.colorScheme.error else palette.accentSecondary
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(CraftSpacing.Sm)
                ) {
                    TelemetryCard(
                        modifier = Modifier.weight(1f),
                        title = if (isBn) "মেইন অ্যাকাউন্ট" else "Main Accounts",
                        subtitle = if (isBn) "ক্লাউড ড্রাইভ হোস্ট" else "Cloud Drive Hosts",
                        count = counts.mainUsers,
                        accentColor = palette.accentPrimary,
                        icon = Icons.Default.Person
                    )
                    TelemetryCard(
                        modifier = Modifier.weight(1f),
                        title = if (isBn) "সাব অ্যাকাউন্ট" else "Sub Accounts",
                        subtitle = if (isBn) "ফ্যামিলি মেম্বার" else "Family Members",
                        count = counts.subUsers,
                        accentColor = palette.accentSecondary,
                        icon = Icons.Default.FamilyRestroom
                    )
                }

                Spacer(modifier = Modifier.height(CraftSpacing.Xs))

                CraftSectionHeader(
                    title = if (isBn) "জিও-লোকেশন ও টেলিমেট্রি" else "Live Geolocation & Telemetry"
                )

                CraftCard(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(CraftSpacing.CardPaddingLarge)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CraftSpacing.Xs)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Public,
                            contentDescription = null,
                            tint = palette.accentPrimary,
                            modifier = Modifier.size(CraftSizes.IconMd)
                        )
                        Text(
                            text = if (isBn) "টপ কান্ট্রি" else "Top Countries",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Spacer(modifier = Modifier.height(CraftSpacing.Sm))

                    if (counts.isUnavailable || topCountries.isEmpty()) {
                        LocationRow(
                            name = if (counts.isUnavailable) {
                                if (isBn) "ক্লাউড টেলিমেট্রি অনুপলব্ধ" else "Cloud telemetry unavailable"
                            } else {
                                if (isBn) "কোনো জিও-লোকেশন ডেটা নেই" else "No geolocation data yet"
                            },
                            percentage = "N/A",
                            accent = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        val denominator = topCountries.sumOf { it.count }.coerceAtLeast(1)
                        topCountries.forEachIndexed { idx, entry ->
                            if (idx > 0) {
                                HorizontalDivider(color = palette.surfaceBorder)
                            }
                            val pct = (entry.count * 100) / denominator
                            LocationRow(
                                name = "${entry.country} (${entry.count})",
                                percentage = "$pct%",
                                accent = palette.accentPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryCard(
    modifier: Modifier = Modifier,
    title: String,
    subtitle: String,
    count: Int,
    accentColor: Color,
    icon: ImageVector
) {
    val isBn = isBengaliUi()
    CraftCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = accentColor
            )
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(CraftSizes.IconSm)
            )
        }
        Spacer(modifier = Modifier.height(CraftSpacing.Xs))
        Text(
            text = if (isBn) "$count জন" else "$count users",
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun LocationRow(
    name: String,
    percentage: String,
    accent: Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = CraftSpacing.Xs),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        CraftBadge(text = percentage, accent = accent)
    }
}
