package com.pocketagy.app.ui.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pocketagy.app.core.model.GitDiffFile
import com.pocketagy.app.core.model.ProjectDiffResponse
import com.pocketagy.app.core.model.WorkspaceFileContent
import com.pocketagy.app.core.model.WorkspaceFileEntry
import com.pocketagy.app.ui.common.HapticCue
import com.pocketagy.app.ui.common.performPocketHaptic
import com.pocketagy.app.ui.components.ImageLightboxDialog
import com.pocketagy.app.ui.components.markdown.CodeBlockCard
import com.pocketagy.app.ui.components.markdown.MarkdownText
import com.pocketagy.app.ui.theme.StatusBackgroundTask
import com.pocketagy.app.ui.theme.StatusError
import com.pocketagy.app.ui.theme.StatusRunning
import com.pocketagy.app.ui.theme.StatusWarning
import com.pocketagy.app.ui.viewmodel.OpenedWorkspaceImage
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectDiffDialog(
    projectName: String,
    diff: ProjectDiffResponse?,
    isLoading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    initialFilePath: String? = null,
) {
    var selectedFile by remember { mutableStateOf<GitDiffFile?>(null) }
    var appliedInitialSelection by remember(initialFilePath) { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    val view = LocalView.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(diff, initialFilePath) {
        if (!appliedInitialSelection && !initialFilePath.isNullOrBlank() && diff != null) {
            val normalizedTarget = initialFilePath.replace('\\', '/').trimStart('/')
            val match = diff.files.firstOrNull { file ->
                val p = file.path.replace('\\', '/').trimStart('/')
                p.equals(normalizedTarget, ignoreCase = true) ||
                    p.endsWith("/$normalizedTarget", ignoreCase = true) ||
                    normalizedTarget.endsWith("/$p", ignoreCase = true)
            }
            if (match != null) {
                selectedFile = match
                appliedInitialSelection = true
            }
        }
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1600)
            copied = false
        }
    }

    Dialog(
        onDismissRequest = {
            if (selectedFile != null) {
                selectedFile = null
            } else {
                onDismiss()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                    navigationIcon = {
                        if (selectedFile != null) {
                            IconButton(onClick = { selectedFile = null }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = "Back to changed files",
                                )
                            }
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = selectedFile?.path ?: "Git Diff · $projectName",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val subtitle = selectedFile?.let { file ->
                                "+${file.additions}  -${file.deletions}  (${file.status})"
                            } ?: diff?.branch?.let { branch ->
                                "Branch: $branch"
                            }
                            if (!subtitle.isNullOrBlank()) {
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    actions = {
                        if (selectedFile != null) {
                            IconButton(
                                onClick = {
                                    val text = selectedFile?.unifiedDiff ?: return@IconButton
                                    clipboardManager.setText(AnnotatedString(text))
                                    view.performPocketHaptic(HapticCue.COPY)
                                    copied = true
                                },
                                enabled = !selectedFile?.unifiedDiff.isNullOrBlank(),
                            ) {
                                Icon(
                                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                    contentDescription = "Copy diff",
                                    tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        } else {
                            IconButton(onClick = onRefresh, enabled = !isLoading) {
                                if (isLoading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "Refresh diff",
                                    )
                                }
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close diff viewer",
                            )
                        }
                    },
                )
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding(),
            ) {
                when {
                    isLoading && diff == null -> {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }

                    !error.isNullOrBlank() -> {
                        WorkspaceErrorBanner(
                            message = error,
                            modifier = Modifier
                                .padding(16.dp)
                                .align(Alignment.TopCenter),
                        )
                    }

                    selectedFile != null -> {
                        UnifiedDiffViewer(
                            unifiedDiff = selectedFile!!.unifiedDiff,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    else -> {
                        val files = diff?.files.orEmpty()
                        if (files.isEmpty()) {
                            Text(
                                text = "Working tree is clean — no uncommitted changes.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(24.dp),
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(items = files, key = { it.path }) { file ->
                                    DiffFileRow(
                                        file = file,
                                        onClick = { selectedFile = file },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffFileRow(
    file: GitDiffFile,
    onClick: () -> Unit,
) {
    val badgeColor = when (file.status.uppercase()) {
        "A", "??" -> StatusRunning
        "D" -> StatusError
        else -> StatusWarning
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = badgeColor.copy(alpha = 0.16f),
            ) {
                Text(
                    text = file.status,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = badgeColor,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }
            Text(
                text = file.path,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (file.additions > 0) {
                    Text(
                        text = "+${file.additions}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                        color = StatusRunning,
                    )
                }
                if (file.deletions > 0) {
                    Text(
                        text = "-${file.deletions}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                        color = StatusError,
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "Inspect diff",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun UnifiedDiffViewer(
    unifiedDiff: String,
    modifier: Modifier = Modifier,
) {
    if (unifiedDiff.isBlank()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text(
                text = "No textual unified diff available (untracked or binary file).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp),
            )
        }
        return
    }

    val lines = remember(unifiedDiff) { unifiedDiff.lines() }
    val sharedHorizontalScroll = rememberScrollState()

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        itemsIndexed(
            items = lines,
            key = { index, _ -> index },
        ) { _, line ->
            val kind = classifyDiffLine(line)
            val bgColor = when (kind) {
                DiffLineKind.ADD -> StatusRunning.copy(alpha = 0.14f)
                DiffLineKind.REMOVE -> StatusError.copy(alpha = 0.14f)
                DiffLineKind.HUNK -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                else -> Color.Transparent
            }
            val textColor = when (kind) {
                DiffLineKind.ADD -> StatusRunning
                DiffLineKind.REMOVE -> StatusError
                DiffLineKind.HUNK -> MaterialTheme.colorScheme.primary
                DiffLineKind.HEADER -> MaterialTheme.colorScheme.onSurfaceVariant
                DiffLineKind.CONTEXT -> MaterialTheme.colorScheme.onSurface
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bgColor)
                    .horizontalScroll(sharedHorizontalScroll)
                    .padding(horizontal = 12.dp, vertical = 1.dp),
            ) {
                Text(
                    text = if (line.isEmpty()) " " else line,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    ),
                    color = textColor,
                    softWrap = false,
                )
            }
        }
        item(key = "diff_bottom_spacer") {
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectFilesDialog(
    projectName: String,
    currentPath: String,
    entries: List<WorkspaceFileEntry>,
    isLoadingList: Boolean,
    listError: String?,
    openedFile: WorkspaceFileContent?,
    openedImage: OpenedWorkspaceImage? = null,
    isLoadingFile: Boolean,
    fileError: String?,
    onNavigateDir: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onCloseFile: () -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val clipboardManager = LocalClipboardManager.current
    val view = LocalView.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1600)
            copied = false
        }
    }

    Dialog(
        onDismissRequest = {
            when {
                openedFile != null -> onCloseFile()
                currentPath.isNotBlank() -> {
                    val parent = currentPath.substringBeforeLast('/', missingDelimiterValue = "")
                    onNavigateDir(parent)
                }
                else -> onDismiss()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                    navigationIcon = {
                        when {
                            openedFile != null -> {
                                IconButton(onClick = onCloseFile) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "Back to files",
                                    )
                                }
                            }

                            currentPath.isNotBlank() -> {
                                IconButton(
                                    onClick = {
                                        val parent = currentPath.substringBeforeLast('/', missingDelimiterValue = "")
                                        onNavigateDir(parent)
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "Parent folder",
                                    )
                                }
                            }
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = openedFile?.relativePath?.substringAfterLast('/') ?: "Files · $projectName",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = openedFile?.relativePath ?: if (currentPath.isBlank()) "/" else "/$currentPath",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        if (openedFile != null) {
                            IconButton(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(openedFile.content))
                                    view.performPocketHaptic(HapticCue.COPY)
                                    copied = true
                                },
                            ) {
                                Icon(
                                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                    contentDescription = "Copy file",
                                    tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        } else {
                            IconButton(onClick = onRefresh, enabled = !isLoadingList) {
                                if (isLoadingList) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "Refresh directory",
                                    )
                                }
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close file browser",
                            )
                        }
                    },
                )
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding(),
            ) {
                when {
                    isLoadingFile -> {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }

                    !fileError.isNullOrBlank() -> {
                        WorkspaceErrorBanner(
                            message = fileError,
                            modifier = Modifier
                                .padding(16.dp)
                                .align(Alignment.TopCenter),
                        )
                    }

                    openedFile != null -> {
                        val isMarkdown = openedFile.relativePath.endsWith(".md", ignoreCase = true)
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            if (isMarkdown) {
                                MarkdownText(
                                    markdown = openedFile.content,
                                    color = MaterialTheme.colorScheme.onBackground,
                                )
                            } else {
                                val ext = openedFile.relativePath
                                    .substringAfterLast('.', missingDelimiterValue = "")
                                    .lowercase()
                                    .ifBlank { null }
                                CodeBlockCard(
                                    code = openedFile.content,
                                    language = ext,
                                )
                            }
                            Spacer(modifier = Modifier.height(24.dp))
                        }
                    }

                    else -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            // Breadcrumb bar
                            BreadcrumbRow(
                                currentPath = currentPath,
                                onNavigateDir = onNavigateDir,
                            )

                            if (!listError.isNullOrBlank()) {
                                WorkspaceErrorBanner(
                                    message = listError,
                                    modifier = Modifier.padding(16.dp),
                                )
                            } else if (isLoadingList && entries.isEmpty()) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator()
                                }
                            } else if (entries.isEmpty()) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "Directory is empty.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    items(items = entries, key = { it.relativePath }) { entry ->
                                        WorkspaceEntryRow(
                                            entry = entry,
                                            onClick = {
                                                if (entry.isDirectory) {
                                                    onNavigateDir(entry.relativePath)
                                                } else {
                                                    onOpenFile(entry.relativePath)
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    openedImage?.let { img ->
        ImageLightboxDialog(
            title = img.fileName,
            subtitle = img.relativePath,
            mimeType = img.mimeType,
            bitmap = img.bitmap,
            rawBytes = img.rawBytes,
            isLoading = img.isLoading,
            error = img.error,
            onDismiss = onCloseFile,
        )
    }
}

@Composable
private fun BreadcrumbRow(
    currentPath: String,
    onNavigateDir: (String) -> Unit,
) {
    val segments = remember(currentPath) {
        currentPath.split('/').filter { it.isNotBlank() }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "root",
            style = MaterialTheme.typography.labelMedium,
            color = if (segments.isEmpty()) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.primary
            },
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable { onNavigateDir("") }
                .padding(horizontal = 6.dp, vertical = 4.dp),
        )
        segments.forEachIndexed { index, segment ->
            Text(
                text = "/",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val targetPath = segments.take(index + 1).joinToString("/")
            val isLast = index == segments.lastIndex
            Text(
                text = segment,
                style = MaterialTheme.typography.labelMedium,
                color = if (isLast) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(enabled = !isLast) { onNavigateDir(targetPath) }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun WorkspaceEntryRow(
    entry: WorkspaceFileEntry,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = when {
                    entry.isDirectory -> Icons.Rounded.Folder
                    entry.isImage -> Icons.Rounded.Image
                    else -> Icons.Rounded.Description
                },
                contentDescription = null,
                tint = when {
                    entry.isDirectory -> MaterialTheme.colorScheme.primary
                    entry.isImage -> StatusBackgroundTask
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = entry.name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!entry.isDirectory && entry.sizeBytes > 0L) {
                Text(
                    text = formatFileSize(entry.sizeBytes),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (entry.isDirectory) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "Open folder",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun WorkspaceErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = StatusError.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, StatusError.copy(alpha = 0.45f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = StatusError,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

private fun formatFileSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
