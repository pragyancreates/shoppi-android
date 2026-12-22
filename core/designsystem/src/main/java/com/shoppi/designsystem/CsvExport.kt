package com.shoppi.designsystem

import java.io.OutputStream
import kotlinx.coroutines.CoroutineDispatcher
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import java.io.Writer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

typealias StartCsvExport = (String, suspend (Writer) -> Unit) -> Unit

internal enum class ExportPhase { Idle, Preparing, Launch, Waiting, Writing, Done, Failed, Cancelled }

internal class CsvExportModel(private val saved: SavedStateHandle) : ViewModel() {
    internal var io: CoroutineDispatcher = Dispatchers.IO
    private var token: String?
        get() = saved["pendingCsvId"]
        set(value) { saved["pendingCsvId"] = value }

    val phase = MutableStateFlow(if (token == null) ExportPhase.Idle else ExportPhase.Waiting)
    private var name = ""

    fun start(cache: File, filename: String, write: suspend (Writer) -> Unit) {
        if (phase.value != ExportPhase.Idle) return
        phase.value = ExportPhase.Preparing
        name = filename
        viewModelScope.launch {
            val id = UUID.randomUUID().toString()
            val file = File(cache, "csv-$id.tmp")
            try {
                withContext(io) {
                    // Recover abandoned snapshots after process death. Only touch our own files.
                    val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
                    cache.listFiles()?.filter {
                        it.name.matches(Regex("csv-[a-f0-9-]{36}\\.tmp")) && it.lastModified() < cutoff
                    }?.forEach { it.delete() }
                    file.bufferedWriter().use { write(it) }
                }
                token = id
                phase.value = ExportPhase.Launch
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                phase.value = ExportPhase.Failed
            } finally {
                if (token != id) withContext(io + kotlinx.coroutines.NonCancellable) {
                    file.delete()
                }
            }
        }
    }

    fun launchPicker(cache: File, launch: (String) -> Unit) {
        if (phase.value != ExportPhase.Launch) return
        phase.value = ExportPhase.Waiting
        try {
            launch(name)
        } catch (_: Exception) {
            finish(cache, null, ExportPhase.Failed)
        }
    }

    fun finish(cache: File, open: (() -> OutputStream?)?, empty: ExportPhase = ExportPhase.Cancelled) {
        if (phase.value != ExportPhase.Waiting) return
        val id = token ?: return
        token = null
        phase.value = ExportPhase.Writing
        viewModelScope.launch {
            phase.value = try {
                withContext(io) {
                    val file = File(cache, "csv-$id.tmp")
                    try {
                        if (open == null) return@withContext empty
                        file.inputStream().use { input ->
                            checkNotNull(open()).use {
                                input.copyTo(it)
                            }
                        }
                        ExportPhase.Done
                    } finally {
                        file.delete()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ExportPhase.Failed
            }
        }
    }
}

@Composable
fun rememberCsvExport(
    key: String,
    onSuccess: () -> Unit = {},
    onCancel: () -> Unit = {},
    onFailure: suspend () -> Unit,
): StartCsvExport {
    val context = LocalContext.current.applicationContext
    val model = viewModel<CsvExportModel>(key = "csv-$key")
    val phase by model.phase.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        model.finish(context.cacheDir, uri?.let { destination ->
            { context.contentResolver.openOutputStream(destination, "wt") }
        })
    }
    val scope = rememberCoroutineScope()
    LaunchedEffect(phase) {
        when (phase) {
            ExportPhase.Launch -> model.launchPicker(context.cacheDir) { picker.launch(it) }
            ExportPhase.Done, ExportPhase.Cancelled, ExportPhase.Failed -> {
                val result = phase
                model.phase.value = ExportPhase.Idle
                when (result) {
                    ExportPhase.Done -> onSuccess()
                    ExportPhase.Cancelled -> onCancel()
                    else -> scope.launch { onFailure() }
                }
            }
            else -> Unit
        }
    }
    return { filename, write -> model.start(context.cacheDir, filename, write) }
}
