package com.pocketagy.app.ui.workspace

enum class DiffLineKind {
    HEADER,
    HUNK,
    ADD,
    REMOVE,
    CONTEXT,
}

/**
 * Pure line classifier for unified git diff rendering (unit-tested in JVM).
 */
fun classifyDiffLine(line: String): DiffLineKind = when {
    line.startsWith("@@") -> DiffLineKind.HUNK
    line.startsWith("diff --git ") ||
        line.startsWith("index ") ||
        line.startsWith("--- ") ||
        line.startsWith("+++ ") ||
        line.startsWith("new file mode") ||
        line.startsWith("deleted file mode") -> DiffLineKind.HEADER
    line.startsWith("+") -> DiffLineKind.ADD
    line.startsWith("-") -> DiffLineKind.REMOVE
    else -> DiffLineKind.CONTEXT
}
