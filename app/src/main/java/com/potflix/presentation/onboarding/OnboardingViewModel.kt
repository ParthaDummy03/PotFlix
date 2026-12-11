package com.potflix.presentation.onboarding

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.potflix.data.local.preferences.ServerPreferences
import com.potflix.data.remote.BdixEndpoint
import com.potflix.data.remote.BdixServerManager
import com.potflix.worker.SyncWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val serverPreferences: ServerPreferences,
    private val application: Application,
    private val bdixServerManager: BdixServerManager
) : ViewModel() {

    private val _bdixServers = MutableStateFlow<List<BdixEndpoint>>(emptyList())
    val bdixServers = _bdixServers.asStateFlow()

    private val _selectedServer = MutableStateFlow<BdixEndpoint?>(null)
    val selectedServer = _selectedServer.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning = _isScanning.asStateFlow()

    private val _scanMessage = MutableStateFlow("Preparing BDIX scan...")
    val scanMessage = _scanMessage.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing = _isSyncing.asStateFlow()

    private val _syncProgress = MutableStateFlow("Preparing your library...")
    val syncProgress = _syncProgress.asStateFlow()

    private val _syncPercentage = MutableStateFlow(0f)
    val syncPercentage = _syncPercentage.asStateFlow()

    private val _onboardingComplete = MutableStateFlow(false)
    val onboardingComplete = _onboardingComplete.asStateFlow()

    private var waitingForInitialSync = false

    init {
        observeWorkManager()
        scanBdixServers()
    }

    fun scanBdixServers() {
        if (_isScanning.value) return
        viewModelScope.launch {
            _isScanning.value = true
            _scanMessage.value = "Loading BDIX server lists and checking endpoints..."
            try {
                val results = withContext(Dispatchers.IO) { bdixServerManager.scanAll() }
                _bdixServers.value = results
                val fastest = results.filter { it.isReachable }
                    .minByOrNull { it.latencyMs ?: Long.MAX_VALUE }
                _selectedServer.value = fastest
                _scanMessage.value = "Scan complete: ${results.count { it.isReachable }} online, ${results.count { !it.isReachable }} offline."
                serverPreferences.setInitialBdixScanCompleted(true)
            } catch (e: Exception) {
                _scanMessage.value = "BDIX scan failed: ${e.message ?: "Check your internet connection and retry."}"
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun selectServer(endpoint: BdixEndpoint) {
        if (endpoint.isReachable) _selectedServer.value = endpoint
    }

    fun continueWithSelectedServer() {
        val endpoint = _selectedServer.value ?: return
        waitingForInitialSync = true
        serverPreferences.setBdixServer(endpoint.name, endpoint.url)
        serverPreferences.setInitialBdixScanCompleted(true)
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(androidx.work.workDataOf("isInitialLoad" to true, "isFullSync" to true))
            .build()
        WorkManager.getInstance(application)
            .enqueueUniqueWork("ManualSync", ExistingWorkPolicy.REPLACE, request)
    }

    private fun observeWorkManager() {
        WorkManager.getInstance(application)
            .getWorkInfosForUniqueWorkLiveData("ManualSync")
            .observeForever { workInfos ->
                if (!waitingForInitialSync) return@observeForever
                val info = workInfos?.firstOrNull() ?: return@observeForever
                _isSyncing.value = info.state == androidx.work.WorkInfo.State.RUNNING ||
                    info.state == androidx.work.WorkInfo.State.ENQUEUED
                if (info.state == androidx.work.WorkInfo.State.RUNNING) {
                    _syncProgress.value = info.progress.getString("progress_msg") ?: "Scanning selected BDIX server..."
                    _syncPercentage.value = info.progress.getFloat("progress_pct", 0f) / 100f
                }
                if (info.state == androidx.work.WorkInfo.State.SUCCEEDED) {
                    serverPreferences.setOnboardingCompleted(true)
                    _onboardingComplete.value = true
                }
                if (info.state == androidx.work.WorkInfo.State.FAILED) {
                    _syncProgress.value = "Library scan failed. You can retry from Settings."
                    serverPreferences.setOnboardingCompleted(true)
                    _onboardingComplete.value = true
                }
            }
    }
}
