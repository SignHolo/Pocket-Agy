package com.pocketagy.app.ui.viewmodel

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketagy.app.core.model.AutomationItem
import com.pocketagy.app.core.model.CrowdControlRunItem
import com.pocketagy.app.core.model.PluginItem
import com.pocketagy.app.core.model.ProjectDiffResponse
import com.pocketagy.app.core.model.WorkspaceFileContent
import com.pocketagy.app.core.model.WorkspaceFileEntry
import com.pocketagy.app.data.PocketAgyRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class OpenedWorkspaceImage(
    val relativePath: String,
    val fileName: String,
    val mimeType: String,
    val bitmap: Bitmap?,
    val rawBytes: ByteArray?,
    val isLoading: Boolean = false,
    val error: String? = null,
)

data class Phase5UiState(
    val automations: List<AutomationItem> = emptyList(),
    val isLoadingAutomations: Boolean = false,
    val togglingAutomationId: String? = null,
    val automationsError: String? = null,
    val plugins: List<PluginItem> = emptyList(),
    val crowdControlRuns: List<CrowdControlRunItem> = emptyList(),
    val isLoadingPlugins: Boolean = false,
    val pluginsError: String? = null,
    val diffResponse: ProjectDiffResponse? = null,
    val isLoadingDiff: Boolean = false,
    val diffError: String? = null,
    val filesProjectId: String? = null,
    val filesPath: String = "",
    val fileEntries: List<WorkspaceFileEntry> = emptyList(),
    val isLoadingFiles: Boolean = false,
    val filesError: String? = null,
    val openedFile: WorkspaceFileContent? = null,
    val openedImage: OpenedWorkspaceImage? = null,
    val isLoadingFileContent: Boolean = false,
    val fileContentError: String? = null,
)

@HiltViewModel
class Phase5ViewModel @Inject constructor(
    private val repository: PocketAgyRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(Phase5UiState())
    val uiState: StateFlow<Phase5UiState> = _uiState.asStateFlow()

    private var automationsJob: Job? = null
    private var pluginsJob: Job? = null
    private var diffJob: Job? = null
    private var filesJob: Job? = null
    private var fileContentJob: Job? = null

    fun loadAutomations() {
        automationsJob?.cancel()
        automationsJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingAutomations = true, automationsError = null) }
            repository.listAutomations().fold(
                onSuccess = { items ->
                    _uiState.update {
                        it.copy(
                            automations = items,
                            isLoadingAutomations = false,
                            automationsError = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingAutomations = false,
                            automationsError = err.message ?: "Failed to load automations.",
                        )
                    }
                },
            )
        }
    }

    fun toggleAutomation(automationId: String, enabled: Boolean) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(togglingAutomationId = automationId, automationsError = null)
            }
            repository.setAutomationEnabled(automationId, enabled).fold(
                onSuccess = { updated ->
                    _uiState.update { state ->
                        state.copy(
                            automations = state.automations.map { item ->
                                if (item.id == updated.id) updated else item
                            },
                            togglingAutomationId = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            togglingAutomationId = null,
                            automationsError = err.message ?: "Failed to update automation.",
                        )
                    }
                },
            )
        }
    }

    fun loadPluginsAndRuns() {
        pluginsJob?.cancel()
        pluginsJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingPlugins = true, pluginsError = null) }
            coroutineScope {
                val pluginsDeferred = async { repository.listPlugins() }
                val runsDeferred = async { repository.listCrowdControlRuns() }
                val pluginsResult = pluginsDeferred.await()
                val runsResult = runsDeferred.await()

                val firstError = pluginsResult.exceptionOrNull()?.message
                    ?: runsResult.exceptionOrNull()?.message

                _uiState.update { state ->
                    state.copy(
                        plugins = pluginsResult.getOrDefault(state.plugins),
                        crowdControlRuns = runsResult.getOrDefault(state.crowdControlRuns),
                        isLoadingPlugins = false,
                        pluginsError = firstError,
                    )
                }
            }
        }
    }

    fun loadProjectDiff(projectId: String) {
        diffJob?.cancel()
        diffJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingDiff = true,
                    diffError = null,
                )
            }
            repository.getProjectDiff(projectId).fold(
                onSuccess = { diff ->
                    _uiState.update {
                        it.copy(
                            diffResponse = diff,
                            isLoadingDiff = false,
                            diffError = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingDiff = false,
                            diffError = err.message ?: "Failed to load project diff.",
                        )
                    }
                },
            )
        }
    }

    fun loadProjectFiles(projectId: String, path: String = "") {
        filesJob?.cancel()
        fileContentJob?.cancel()
        filesJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    filesProjectId = projectId,
                    filesPath = path,
                    isLoadingFiles = true,
                    filesError = null,
                    openedFile = null,
                    isLoadingFileContent = false,
                    fileContentError = null,
                )
            }
            repository.listProjectFiles(projectId, path).fold(
                onSuccess = { response ->
                    _uiState.update {
                        it.copy(
                            filesPath = response.path,
                            fileEntries = response.entries,
                            isLoadingFiles = false,
                            filesError = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingFiles = false,
                            filesError = err.message ?: "Failed to list workspace files.",
                        )
                    }
                },
            )
        }
    }

    fun openProjectFile(projectId: String, path: String) {
        fileContentJob?.cancel()
        fileContentJob = viewModelScope.launch {
            val normalizedPath = path.replace('\\', '/').trimStart('/')
            val parentDir = normalizedPath.substringBeforeLast('/', "")
            val fileName = normalizedPath.substringAfterLast('/').ifBlank { normalizedPath }
            val ext = fileName.substringAfterLast('.', "").lowercase()
            val isImage = ext in WorkspaceFileEntry.IMAGE_EXTENSIONS

            if (isImage) {
                _uiState.update {
                    it.copy(
                        filesProjectId = projectId,
                        filesPath = if (it.filesProjectId == projectId) it.filesPath else parentDir,
                        openedFile = null,
                        fileContentError = null,
                        isLoadingFileContent = false,
                        openedImage = OpenedWorkspaceImage(
                            relativePath = normalizedPath,
                            fileName = fileName,
                            mimeType = "image/$ext",
                            bitmap = null,
                            rawBytes = null,
                            isLoading = true,
                        ),
                    )
                }
                repository.getProjectFileRawBytes(projectId, normalizedPath).fold(
                    onSuccess = { (mime, bytes) ->
                        val bmp = withContext(Dispatchers.Default) { decodeSampledBitmap(bytes) }
                        _uiState.update {
                            it.copy(
                                openedImage = OpenedWorkspaceImage(
                                    relativePath = normalizedPath,
                                    fileName = fileName,
                                    mimeType = mime,
                                    bitmap = bmp,
                                    rawBytes = bytes,
                                    isLoading = false,
                                    error = if (bmp == null) "Unable to decode image ($mime)." else null,
                                ),
                            )
                        }
                    },
                    onFailure = { err ->
                        _uiState.update {
                            it.copy(
                                openedImage = OpenedWorkspaceImage(
                                    relativePath = normalizedPath,
                                    fileName = fileName,
                                    mimeType = "image/$ext",
                                    bitmap = null,
                                    rawBytes = null,
                                    isLoading = false,
                                    error = err.message ?: "Failed to load image.",
                                ),
                            )
                        }
                    },
                )
                return@launch
            }

            _uiState.update {
                it.copy(
                    filesProjectId = projectId,
                    filesPath = if (it.filesProjectId == projectId) it.filesPath else parentDir,
                    openedImage = null,
                    isLoadingFileContent = true,
                    fileContentError = null,
                )
            }
            repository.readProjectFile(projectId, normalizedPath).fold(
                onSuccess = { content ->
                    _uiState.update {
                        it.copy(
                            openedFile = content,
                            isLoadingFileContent = false,
                            fileContentError = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingFileContent = false,
                            fileContentError = err.message ?: "Failed to read file.",
                        )
                    }
                },
            )
        }
    }

    fun closeProjectFile() {
        fileContentJob?.cancel()
        _uiState.update {
            it.copy(
                openedFile = null,
                openedImage = null,
                isLoadingFileContent = false,
                fileContentError = null,
            )
        }
    }

    private fun decodeSampledBitmap(bytes: ByteArray): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        var longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / 2 >= 2048) {
            sample *= 2
            longest /= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.getOrNull()

    fun clearDiffState() {
        diffJob?.cancel()
        _uiState.update {
            it.copy(diffResponse = null, isLoadingDiff = false, diffError = null)
        }
    }

    fun clearFilesState() {
        filesJob?.cancel()
        fileContentJob?.cancel()
        _uiState.update {
            it.copy(
                filesProjectId = null,
                filesPath = "",
                fileEntries = emptyList(),
                isLoadingFiles = false,
                filesError = null,
                openedFile = null,
                isLoadingFileContent = false,
                fileContentError = null,
            )
        }
    }
}
