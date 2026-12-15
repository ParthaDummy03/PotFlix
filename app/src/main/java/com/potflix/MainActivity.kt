package com.potflix

import android.os.Bundle
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.potflix.presentation.navigation.BottomNavBar
import com.potflix.presentation.navigation.PotFlixNavGraph
import com.potflix.presentation.theme.PousheTheme
import com.potflix.presentation.theme.PousheBackdrop
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val syncWorkInfo = mutableStateOf<WorkInfo?>(null)
    private val oneTimeSyncWorkInfo = mutableStateOf<WorkInfo?>(null)
    private val periodicSyncWorkInfo = mutableStateOf<WorkInfo?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        splashScreen.setOnExitAnimationListener { splash ->
            splash.view.animate().alpha(0f).scaleX(1.06f).scaleY(1.06f)
                .setDuration(360L).withEndAction { splash.remove() }.start()
        }
        super.onCreate(savedInstanceState)
        scheduleCatalogSync()
        com.potflix.presentation.theme.PousheThemeController.initialize(this)
        WorkManager.getInstance(this)
            .getWorkInfosByTagLiveData("PousheCatalogSync")
            .observe(this) { workInfos ->
                oneTimeSyncWorkInfo.value = workInfos.firstOrNull {
                    it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
                }
                syncWorkInfo.value = oneTimeSyncWorkInfo.value ?: periodicSyncWorkInfo.value
            }
        WorkManager.getInstance(this)
            .getWorkInfosByTagLiveData("PoushePeriodicCatalogSync")
            .observe(this) { workInfos ->
                periodicSyncWorkInfo.value = workInfos.firstOrNull {
                    it.state == WorkInfo.State.RUNNING
                }
                syncWorkInfo.value = oneTimeSyncWorkInfo.value ?: periodicSyncWorkInfo.value
            }

        setContent {
            val themeMode = com.potflix.presentation.theme.PousheThemeController.mode
            PousheTheme(mode = themeMode) {
                Box(modifier = Modifier.fillMaxSize()) {
                PousheBackdrop(mode = themeMode, modifier = Modifier.matchParentSize())
                val navController = rememberNavController()
                val isTv = remember { com.potflix.util.TvUtils.isTelevision(this@MainActivity) }
                // Server discovery is managed from Settings > Content Server.
                val startDest = com.potflix.presentation.navigation.Screen.Home.route
                
                if (isTv) {
                    // TV Layout: Side Rail + Content
                    Row(modifier = Modifier.fillMaxSize()) {
                        com.potflix.presentation.navigation.TvSideNavRail(navController = navController)
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = androidx.compose.ui.graphics.Color.Transparent
                        ) {
                            PotFlixNavGraph(
                                navController = navController,
                                startDestination = startDest
                            )
                        }
                    }
                } else {
                    // Mobile Layout: Bottom Nav Bar
                    Scaffold(
                        containerColor = androidx.compose.ui.graphics.Color.Transparent,
                        bottomBar = {
                            Column {
                                SyncProgressBanner(syncWorkInfo.value)
                                BottomNavBar(navController = navController)
                            }
                        }
                    ) { innerPadding ->
                        Surface(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = innerPadding.calculateBottomPadding()),
                            color = androidx.compose.ui.graphics.Color.Transparent
                        ) {
                            PotFlixNavGraph(
                                navController = navController,
                                startDestination = startDest
                            )
                        }
                    }
                }
                }
            }
        }
    }
}


private fun MainActivity.scheduleCatalogSync() {
    val workManager = WorkManager.getInstance(this)
    val network = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    val periodic = PeriodicWorkRequestBuilder<com.potflix.worker.SyncWorker>(24, TimeUnit.HOURS)
        .setConstraints(network)
        .addTag("PoushePeriodicCatalogSync")
        .build()
    workManager.enqueueUniquePeriodicWork(
        "PoushePeriodicSync",
        ExistingPeriodicWorkPolicy.KEEP,
        periodic
    )

    val prefs = getSharedPreferences("potflix_prefs", android.content.Context.MODE_PRIVATE)
    val lastSync = prefs.getLong("last_sync_time", 0L)
    val catalogCrawlVersion = prefs.getInt("catalog_crawl_version", 0)
    val syncIsDue = catalogCrawlVersion < 3 ||
        lastSync == 0L ||
        System.currentTimeMillis() - lastSync >= TimeUnit.HOURS.toMillis(24)
    if (syncIsDue) {
        val initial = OneTimeWorkRequestBuilder<com.potflix.worker.SyncWorker>()
            .setConstraints(network)
            .setInputData(workDataOf("isFullSync" to true))
            .addTag("PousheCatalogSync")
            .build()
        workManager.enqueueUniqueWork("ManualSync", ExistingWorkPolicy.KEEP, initial)
    }
}

@Composable
private fun SyncProgressBanner(workInfo: WorkInfo?) {
    if (workInfo == null) return
    val message = workInfo.progress.getString("progress_msg") ?: "Syncing Poushe catalog..."
    val progress = workInfo.progress.getFloat("progress_pct", 0f).coerceIn(0f, 100f) / 100f
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.96f)
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(message, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            Spacer(modifier = Modifier.height(5.dp))
            LinearProgressIndicator(
                progress = progress,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
