package com.pocketagy.app

import com.pocketagy.app.core.model.AutomationsResponse
import com.pocketagy.app.core.model.CrowdControlRunsResponse
import com.pocketagy.app.core.model.PluginsResponse
import com.pocketagy.app.core.model.ProjectDiffResponse
import com.pocketagy.app.core.model.WorkspaceFileContent
import com.pocketagy.app.core.model.WorkspaceFilesResponse
import com.pocketagy.app.core.network.validateRemoteHttpsUrl
import com.pocketagy.app.ui.workspace.DiffLineKind
import com.pocketagy.app.ui.workspace.classifyDiffLine
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase5LogicTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Test
    fun decodesPhase5AutomationsPluginsAndWorkspaceDtos() {
        val automationsRaw = """
            {
              "automations": [
                {
                  "id": "pocket-agy",
                  "displayName": "Pocket Agy Bridge",
                  "description": "Local bridge",
                  "enabled": true,
                  "isScheduled": false,
                  "cronExpression": null,
                  "restartPolicy": "always",
                  "projectId": null,
                  "isSelf": true
                },
                {
                  "id": "daily-summary",
                  "displayName": "Daily Summary",
                  "description": "Morning digest",
                  "enabled": false,
                  "isScheduled": true,
                  "cronExpression": "0 9 * * *",
                  "restartPolicy": "never",
                  "projectId": "proj-1",
                  "isSelf": false
                }
              ]
            }
        """.trimIndent()

        val automations = json.decodeFromString(AutomationsResponse.serializer(), automationsRaw)
        assertEquals(2, automations.automations.size)
        assertTrue(automations.automations[0].isSelf)
        assertEquals("0 9 * * *", automations.automations[1].cronExpression)

        val pluginsRaw = """
            {
              "plugins": [
                {
                  "id": "crowd-control",
                  "name": "Crowd-Control",
                  "description": "Orchestrator",
                  "version": "1.2.0",
                  "enabled": true,
                  "hasUiPanel": true
                }
              ]
            }
        """.trimIndent()
        val plugins = json.decodeFromString(PluginsResponse.serializer(), pluginsRaw)
        assertEquals(1, plugins.plugins.size)
        assertTrue(plugins.plugins[0].hasUiPanel)

        val runsRaw = """
            {
              "runs": [
                {
                  "runId": "run-123",
                  "projectId": "proj-1",
                  "projectName": "Pocket Agy",
                  "status": "DONE",
                  "updatedAt": "2026-12-09T06:00:00Z",
                  "summaryMarkdown": "# Done"
                }
              ]
            }
        """.trimIndent()
        val runs = json.decodeFromString(CrowdControlRunsResponse.serializer(), runsRaw)
        assertEquals("DONE", runs.runs.first().status)

        val filesRaw = """
            {
              "projectId": "proj-1",
              "path": "src",
              "entries": [
                { "name": "app.ts", "relativePath": "src/app.ts", "isDirectory": false, "sizeBytes": 420 }
              ]
            }
        """.trimIndent()
        val files = json.decodeFromString(WorkspaceFilesResponse.serializer(), filesRaw)
        assertEquals(1, files.entries.size)
        assertFalse(files.entries.first().isDirectory)

        val contentRaw = """
            {
              "relativePath": "src/app.ts",
              "content": "export const ok = true;",
              "sizeBytes": 23
            }
        """.trimIndent()
        val content = json.decodeFromString(WorkspaceFileContent.serializer(), contentRaw)
        assertEquals("export const ok = true;", content.content)

        val diffRaw = """
            {
              "projectId": "proj-1",
              "branch": "phase-5",
              "files": [
                {
                  "path": "src/app.ts",
                  "status": "M",
                  "additions": 2,
                  "deletions": 1,
                  "unifiedDiff": "diff --git a/src/app.ts b/src/app.ts\n@@ -1 +1,2 @@\n-old\n+new\n+more"
                }
              ]
            }
        """.trimIndent()
        val diff = json.decodeFromString(ProjectDiffResponse.serializer(), diffRaw)
        assertEquals("phase-5", diff.branch)
        assertEquals(2, diff.files.first().additions)
    }

    @Test
    fun classifiesUnifiedDiffLinesCorrectly() {
        assertEquals(DiffLineKind.HEADER, classifyDiffLine("diff --git a/foo.kt b/foo.kt"))
        assertEquals(DiffLineKind.HEADER, classifyDiffLine("index 123456..789abc 100644"))
        assertEquals(DiffLineKind.HEADER, classifyDiffLine("--- a/foo.kt"))
        assertEquals(DiffLineKind.HEADER, classifyDiffLine("+++ b/foo.kt"))
        assertEquals(DiffLineKind.HUNK, classifyDiffLine("@@ -10,4 +10,6 @@ class Foo"))
        assertEquals(DiffLineKind.ADD, classifyDiffLine("+val added = true"))
        assertEquals(DiffLineKind.REMOVE, classifyDiffLine("-val removed = false"))
        assertEquals(DiffLineKind.CONTEXT, classifyDiffLine(" val unchanged = 1"))
    }

    @Test
    fun validatesRemoteHttpsUrlAndRejectsCleartextHttp() {
        val tailscale = validateRemoteHttpsUrl("  https://my-laptop.tailnet.ts.net/  ")
        assertTrue(tailscale.isSuccess)
        assertEquals("https://my-laptop.tailnet.ts.net", tailscale.getOrNull())

        val tunnel = validateRemoteHttpsUrl("HTTPS://agy.example.com")
        assertTrue(tunnel.isSuccess)
        assertEquals("https://agy.example.com", tunnel.getOrNull())

        assertTrue(validateRemoteHttpsUrl("http://my-laptop.tailnet.ts.net").isFailure)
        assertTrue(validateRemoteHttpsUrl("http://192.168.1.6:7842").isFailure)
        assertTrue(validateRemoteHttpsUrl("   ").isFailure)
        assertTrue(validateRemoteHttpsUrl("https://has spaces.example.com").isFailure)
    }
}
