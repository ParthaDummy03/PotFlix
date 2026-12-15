package com.potflix.presentation.settings

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.potflix.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    navController: NavController,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val cacheSize by viewModel.cacheSize.collectAsState()
    val isClearingCache by viewModel.isClearingCache.collectAsState()
    val toastMessage by viewModel.toastMessage.collectAsState()
    val lastSyncTime by viewModel.lastSyncTime.collectAsState()
    val isSyncing by viewModel.isSyncing.collectAsState()
    val updateAvailable by viewModel.updateAvailable.collectAsState()
    
    val context = LocalContext.current
    var showClearCacheDialog by remember { mutableStateOf(false) }

    var showBdixDialog by remember { mutableStateOf(false) }
    val bdixServers by viewModel.bdixServers.collectAsState()
    val isScanningBdix by viewModel.isScanningBdix.collectAsState()
    val bdixScanTotal by viewModel.bdixScanTotal.collectAsState()
    var bdixCategoryFilter by remember { mutableStateOf("Media") }
    val filteredBdixServers = if (bdixCategoryFilter == "Media") {
        bdixServers.filter { it.hasMediaContent }
    } else bdixServers

    
    LaunchedEffect(Unit) { viewModel.checkForUpdates() }

    LaunchedEffect(toastMessage) {
        toastMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearToastMessage()
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            painter = painterResource(R.drawable.poushe_icon),
                            contentDescription = "Poushe Logo",
                            modifier = Modifier.height(34.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Settings", fontWeight = FontWeight.Bold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = com.potflix.presentation.theme.PousheGlassPalette.settingsSurface(com.potflix.presentation.theme.PousheThemeController.mode),
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(vertical = 16.dp, horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Spacer(modifier = Modifier.height(16.dp))
                SettingsSectionTitle("Content Sources")
            }
            
            item {
                SettingsClickableItem(
                    icon = Icons.Default.Settings,
                    title = "Content Server",
                    subtitle = "Scan and combine movies and series from all reachable content sources",
                    onClick = {
                        showBdixDialog = true
                        if (bdixServers.isEmpty()) viewModel.scanBdixServers()
                    }
                )
            }
            
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsSectionTitle("Appearance")
                    Text(
                        text = "Choose how Poushe glass surfaces and backgrounds look.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        com.potflix.presentation.theme.PousheThemeMode.values().forEach { mode ->
                            FilterChip(
                                selected = com.potflix.presentation.theme.PousheThemeController.mode == mode,
                                onClick = { com.potflix.presentation.theme.PousheThemeController.setMode(context, mode) },
                                label = { Text(mode.label) },
                                leadingIcon = {
                                    if (com.potflix.presentation.theme.PousheThemeController.mode == mode) Icon(Icons.Default.Done, contentDescription = null)
                                }
                            )
                        }
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
                SettingsSectionTitle("Storage")
            }
            
            item {
                SettingsClickableItem(
                    icon = Icons.Default.Delete,
                    title = "Clear App Cache",
                    subtitle = "Free up space by clearing temporary files ($cacheSize)",
                    onClick = { showClearCacheDialog = true },
                    isLoading = isClearingCache
                )
            }
            
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsSectionTitle("Catalog Sync")
                    Text(
                        text = "Poushe syncs content automatically when online and refreshes the catalog every 24 hours. Last successful sync: $lastSyncTime",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SettingsClickableItem(
                        icon = Icons.Default.Done,
                        title = if (isSyncing) "Catalog Sync Running" else "Sync Catalog Now",
                        subtitle = if (isSyncing) "Please wait while Poushe scans content sources..." else "Manually scan and refresh the movie and series catalog",
                        onClick = { viewModel.syncDatabase() },
                        isLoading = isSyncing
                    )
                }
            }
            
            item {
                Spacer(modifier = Modifier.height(16.dp))
                SettingsSectionTitle("About")
            }
            
            item {
                SettingsClickableItem(
                    icon = Icons.Default.Info,
                    title = "Check for Updates",
                    subtitle = "Check GitHub for the latest Poushe release",
                    onClick = { viewModel.checkForUpdates() }
                )
            }

            // Developer information intentionally omitted.
            item {
                SettingsClickableItem(
                    icon = Icons.Default.Info,
                    title = "Version",
                    subtitle = "Poushe v${com.potflix.BuildConfig.VERSION_NAME}",
                    onClick = {}
                )
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SettingsSectionTitle("Developed By")
                    Text(
                        text = "CHAGOL\nStudent at East Delta University,\nDepartment of CSE",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 22.sp
                    )
                }
            }
        }
    }

    if (showBdixDialog) {
        AlertDialog(
            onDismissRequest = { showBdixDialog = false },
            title = { Text("BDIX Server Scanner") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "BDIX endpoint health check. Catalog sync automatically combines all configured CTGfun and Plus movie/series sources; no single server is selected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.7f)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { viewModel.scanBdixServers() },
                        enabled = !isScanningBdix,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (isScanningBdix) "Scanning..." else "Deep Scan All / Re-probe")
                    }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Checked: ${bdixServers.size}/${if (isScanningBdix) bdixScanTotal else bdixServers.size}", style = MaterialTheme.typography.labelMedium)
                            Text("Online: ${bdixServers.count { it.isReachable }}", color = Color(0xFF35C66B), style = MaterialTheme.typography.labelMedium)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Offline: ${bdixServers.count { !it.isReachable }}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                            Text("Media: ${bdixServers.count { it.hasMediaContent }}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (isScanningBdix) {
                        LinearProgressIndicator(
                            progress = { if (bdixScanTotal > 0) bdixServers.size.toFloat() / bdixScanTotal else 0f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("Media", "All").forEach { category ->
                            FilterChip(
                                selected = bdixCategoryFilter == category,
                                onClick = { bdixCategoryFilter = category },
                                label = { Text(category) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    if (bdixServers.isEmpty() && !isScanningBdix) {
                        Text("No scan results yet. Tap Deep Scan All.")
                    } else if (filteredBdixServers.isEmpty() && !isScanningBdix) {
                        Text("No media listing detected. Choose All to inspect reachable endpoints.")
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)
                        ) {
                            items(filteredBdixServers, key = { it.url }) { endpoint ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(endpoint.name, fontWeight = FontWeight.SemiBold, color = Color.White)
                                        Text(
                                            endpoint.url,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White.copy(alpha = 0.55f)
                                        )
                                        Text(
                                            "${if (endpoint.isReachable) "Online" else "Offline"} · ${endpoint.latencyMs?.let { "$it ms" } ?: "—"} · ${endpoint.contentStatus}" +
                                                if (endpoint.priority < 99) " · Priority server" else "",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = when {
                                                endpoint.hasMediaContent -> Color(0xFF35C66B)
                                                endpoint.isReachable -> MaterialTheme.colorScheme.tertiary
                                                else -> Color.LightGray
                                            }
                                        )
                                    }
                                    Text(
                                        if (endpoint.hasMediaContent) "Media detected" else "Status only",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (endpoint.hasMediaContent) Color(0xFF35C66B) else Color.LightGray
                                    )
                                }
                                Divider(color = Color.White.copy(alpha = 0.08f))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBdixDialog = false }) {
                    Text("Close", color = Color.White)
                }
            },
            containerColor = Color(0xFF1E1E28)
        )
    }

    updateAvailable?.let { update ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissUpdateDialog() },
            title = { Text("Poushe update available") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Version ${update.versionName} is ready to download.")
                    if (update.releaseNotes.isNotBlank()) {
                        Text(update.releaseNotes, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.downloadUpdate(update) }) {
                    Text("Download & Install")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissUpdateDialog() }) {
                    Text("Later")
                }
            }
        )
    }

    if (showClearCacheDialog) {
        AlertDialog(
            onDismissRequest = { showClearCacheDialog = false },
            title = { Text("Clear Cache") },
            text = { Text("Are you sure you want to clear the app cache? This will free up space but images may take slightly longer to load the next time you browse.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearCacheDialog = false
                        viewModel.clearCache()
                    }
                ) {
                    Text("Clear", color = MaterialTheme.colorScheme.primary)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCacheDialog = false }) {
                    Text("Cancel", color = Color.White)
                }
            },
            containerColor = Color(0xFF1E1E28)
        )
    }
}

@Composable
private fun SettingsSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun SettingsClickableItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    isLoading: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !isLoading, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (isLoading) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        }
    }
}

