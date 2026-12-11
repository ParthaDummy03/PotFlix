package com.potflix.presentation.onboarding

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.potflix.data.remote.BdixEndpoint
import com.potflix.presentation.navigation.Screen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(
    navController: NavController,
    viewModel: OnboardingViewModel = hiltViewModel()
) {
    val servers by viewModel.bdixServers.collectAsState()
    val selected by viewModel.selectedServer.collectAsState()
    val scanning by viewModel.isScanning.collectAsState()
    val scanMessage by viewModel.scanMessage.collectAsState()
    val syncing by viewModel.isSyncing.collectAsState()
    val syncProgress by viewModel.syncProgress.collectAsState()
    val syncPercentage by viewModel.syncPercentage.collectAsState()
    val complete by viewModel.onboardingComplete.collectAsState()

    LaunchedEffect(complete) {
        if (complete) {
            navController.navigate(Screen.Home.route) {
                popUpTo(Screen.Onboarding.route) { inclusive = true }
            }
        }
    }

    val onlineCount = servers.count { it.isReachable }
    val offlineCount = servers.size - onlineCount

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("PotFlix BDIX Setup", fontWeight = FontWeight.Bold) })
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (syncing) {
                Spacer(Modifier.weight(1f))
                Text("Setting up your library...", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(16.dp))
                LinearProgressIndicator(progress = { syncPercentage }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                Text(syncProgress, textAlign = TextAlign.Center)
                Spacer(Modifier.weight(1f))
            } else {
                Text("Scanning all BDIX servers", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(scanMessage, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Text("Online: $onlineCount", color = Color(0xFF35C66B), fontWeight = FontWeight.Bold)
                    Text("Offline: $offlineCount", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                    Text("Total: ${servers.size}", fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(12.dp))
                if (scanning) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(servers, key = { it.url }) { endpoint ->
                        BdixServerRow(
                            endpoint = endpoint,
                            selected = selected?.url == endpoint.url,
                            onClick = { viewModel.selectServer(endpoint) }
                        )
                    }
                }
                Button(
                    onClick = { viewModel.scanBdixServers() },
                    enabled = !scanning,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (scanning) "Scanning..." else "Deep Scan All / Re-probe") }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { viewModel.continueWithSelectedServer() },
                    enabled = selected != null && !scanning,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (selected == null) "No online server found" else "Continue with ${selected?.name}") }
            }
        }
    }
}

@Composable
private fun BdixServerRow(
    endpoint: BdixEndpoint,
    selected: Boolean,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(enabled = endpoint.isReachable, onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant
        ),
        border = if (selected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(endpoint.name, fontWeight = FontWeight.SemiBold)
                Text(endpoint.url, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                Text(
                    if (endpoint.isReachable) "Online • ${endpoint.latencyMs ?: "?"} ms • ${endpoint.source}"
                    else "Offline • ${endpoint.source}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (endpoint.isReachable) Color(0xFF35C66B) else MaterialTheme.colorScheme.error
                )
            }
            if (endpoint.isReachable) {
                Icon(Icons.Default.CheckCircle, contentDescription = "Online", tint = Color(0xFF35C66B))
            } else {
                Icon(Icons.Default.Warning, contentDescription = "Offline", tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}
