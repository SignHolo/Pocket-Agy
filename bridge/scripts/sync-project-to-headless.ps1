# Requires Administrator privileges (to write into another local Windows user's profile).
# Exports/copies an Antigravity 2.0 project + workspace + matching Antigravity 2.0 & ACP sessions
# from your main Windows user into the isolated headless user (default: AgyMobile).
# NEVER copies OAuth credentials, tokens, or Google account files.
#
# Examples (from an elevated PowerShell prompt):
#   # Preview all matching Akagi sessions (both Antigravity 2.0 and CLI/ACP) without modifying anything:
#   .\bridge\scripts\sync-project-to-headless.ps1 -ProjectName Akagi -ListSessions
#
#   # Copy whole Akagi project + ALL matching sessions into AgyMobile, sharing the same Akagi repo folder:
#   .\bridge\scripts\sync-project-to-headless.ps1 -ProjectName Akagi -RestartTask
#
#   # Copy specific session IDs only:
#   .\bridge\scripts\sync-project-to-headless.ps1 -ProjectName Akagi -SessionIds @("uuid-1","uuid-2") -RestartTask
#
#   # Make an isolated copy of the workspace instead of sharing the original repo folder:
#   .\bridge\scripts\sync-project-to-headless.ps1 -ProjectName Akagi -WorkspaceMode Copy -RestartTask

[CmdletBinding()]
param(
  [string]$ProjectName = "Akagi",
  [string]$TargetUsername = "AgyMobile",
  [string]$SourceProfileDir = $env:USERPROFILE,
  [ValidateSet("Shared", "Copy")]
  [string]$WorkspaceMode = "Shared",
  [string[]]$SessionIds = @(),
  [int]$LatestSessions = 0,
  [switch]$IncludeGlobalCustomizations,
  [switch]$ListSessions,
  [switch]$RestartTask
)

$ErrorActionPreference = "Stop"

function Convert-FileUriToWindowsPath([string]$uri) {
  if ([string]::IsNullOrWhiteSpace($uri)) { return $null }
  $decoded = [Uri]::UnescapeDataString($uri)
  if ($decoded -match '^file:///([A-Za-z]:/.*)$') {
    return ($Matches[1] -replace '/', '\')
  }
  return $decoded
}

function Convert-WindowsPathToFileUri([string]$winPath) {
  $normalized = ($winPath -replace '\\', '/')
  if ($normalized -match '^([A-Za-z]):/(.*)$') {
    $drive = $Matches[1].ToLowerInvariant()
    $rest = [Uri]::EscapeUriString($Matches[2])
    return "file:///${drive}%3A/${rest}"
  }
  return "file:///$normalized"
}

function Find-SourceProject([string]$projectsDir, [string]$nameOrId) {
  if (-not (Test-Path $projectsDir)) {
    throw "Source projects directory not found: $projectsDir"
  }
  foreach ($file in (Get-ChildItem -Path $projectsDir -Filter "*.json" -File)) {
    try {
      $obj = Get-Content $file.FullName -Raw | ConvertFrom-Json
      if ($obj.name -ieq $nameOrId -or $obj.id -ieq $nameOrId) {
        return @{ File = $file; Data = $obj }
      }
    } catch {
      continue
    }
  }
  throw "Project '$nameOrId' was not found in '$projectsDir'."
}

function Discover-MatchingSessions([string]$sourceGeminiDir, [string]$workspacePath, [string]$projectId, [string]$projectName) {
  $patterns = @()
  if ($projectId) {
    $patterns += [Regex]::Escape($projectId)
  }
  if ($workspacePath) {
    $slashPath = ($workspacePath -replace '\\', '/')
    $patterns += [Regex]::Escape($workspacePath)
    $patterns += [Regex]::Escape($slashPath)
    $patterns += [Regex]::Escape(($workspacePath -replace '\\', '\\'))
    $patterns += [Regex]::Escape((Convert-WindowsPathToFileUri $workspacePath))
  } else {
    $patterns += [Regex]::Escape($projectName)
  }
  $combinedPattern = "(" + ($patterns -join "|") + ")"

  $roots = @(
    @{ Kind = "antigravity"; Dir = (Join-Path $sourceGeminiDir "antigravity") },
    @{ Kind = "antigravity-cli"; Dir = (Join-Path $sourceGeminiDir "antigravity-cli") }
  )

  $byId = @{}
  foreach ($root in $roots) {
    $brainRoot = Join-Path $root.Dir "brain"
    $convRoot = Join-Path $root.Dir "conversations"
    if (-not (Test-Path $brainRoot)) { continue }

    foreach ($dir in (Get-ChildItem -Path $brainRoot -Directory -ErrorAction SilentlyContinue)) {
      $id = $dir.Name
      $transcript = Join-Path $dir.FullName ".system_generated\logs\transcript.jsonl"
      $dbFile = Join-Path $convRoot "$id.db"
      $hasDb = Test-Path $dbFile
      $matched = $false

      if (Test-Path $transcript) {
        # Scan early lines where workspace paths and initial project context appear
        $head = Get-Content -Path $transcript -TotalCount 30 -ErrorAction SilentlyContinue
        if (($head -join "`n") -match $combinedPattern) {
          $matched = $true
        }
      }

      if ($matched) {
        $mtime = if ($hasDb) { (Get-Item $dbFile).LastWriteTime } else { $dir.LastWriteTime }
        if (-not $byId.ContainsKey($id) -or $mtime -gt $byId[$id].Modified) {
          $byId[$id] = [PSCustomObject]@{
            Id         = $id
            SourceKind = $root.Kind
            SourceRoot = $root.Dir
            HasDb      = $hasDb
            Modified   = $mtime
          }
        }
      }
    }
  }

  return $byId.Values | Sort-Object Modified -Descending
}

$sourceGeminiDir = Join-Path $SourceProfileDir ".gemini"
$sourceProjectsDir = Join-Path $sourceGeminiDir "config\projects"
$projectMatch = Find-SourceProject -projectsDir $sourceProjectsDir -nameOrId $ProjectName
$projectFile = $projectMatch.File
$projectJson = $projectMatch.Data
$projectId = [string]$projectJson.id
$resolvedName = [string]$projectJson.name

$primaryFolderUri = $null
if ($projectJson.projectResources -and $projectJson.projectResources.resources -and $projectJson.projectResources.resources.Count -gt 0) {
  $primaryFolderUri = [string]$projectJson.projectResources.resources[0].folderUri
}
$sourceWorkspacePath = Convert-FileUriToWindowsPath $primaryFolderUri

Write-Host "Found project '$resolvedName' (id=$projectId)" -ForegroundColor Cyan
if ($sourceWorkspacePath) {
  Write-Host "  Source Workspace: $sourceWorkspacePath"
}

$discovered = @(Discover-MatchingSessions -sourceGeminiDir $sourceGeminiDir -workspacePath $sourceWorkspacePath -projectId $projectId -projectName $resolvedName)

if ($ListSessions) {
  Write-Host ""
  Write-Host "Matching sessions for '$resolvedName' (found $($discovered.Count)):" -ForegroundColor Green
  if ($discovered.Count -eq 0) {
    Write-Host "  (none auto-detected; you can still pass explicit -SessionIds @('...'))"
  } else {
    $discovered | Select-Object Id, SourceKind, HasDb, Modified | Format-Table -AutoSize
  }
  exit 0
}

# Verify Administrator privileges before writing into target Windows user's profile
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = New-Object Security.Principal.WindowsPrincipal($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
  throw "Please run this script from an Administrator PowerShell window to write into C:\Users\$TargetUsername."
}

$targetProfileDir = "C:\Users\$TargetUsername"
if (-not (Test-Path $targetProfileDir)) {
  throw "Target user profile '$targetProfileDir' does not exist. Run setup-headless-host.ps1 first."
}

$bridgeSourceDir = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$importHelper = Join-Path $bridgeSourceDir "scripts\import-acp-session.mjs"
$nodeExe = (Get-Command node.exe -ErrorAction Stop).Source

$targetGeminiDir = Join-Path $targetProfileDir ".gemini"
$targetProjectsDir = Join-Path $targetGeminiDir "config\projects"
$targetCliDir = Join-Path $targetGeminiDir "antigravity-cli"
$targetCliConvDir = Join-Path $targetCliDir "conversations"
$targetCliBrainDir = Join-Path $targetCliDir "brain"
$targetCliAnnotDir = Join-Path $targetCliDir "annotations"
$targetDataDir = Join-Path $targetProfileDir ".pocket-agy-data"
$targetAcpStore = Join-Path $targetDataDir "acp-sessions.json"

New-Item -ItemType Directory -Force -Path `
  $targetProjectsDir, $targetCliConvDir, $targetCliBrainDir, $targetCliAnnotDir, $targetDataDir | Out-Null

# 1. Workspace handling (Copy vs Shared)
$targetWorkspacePath = $sourceWorkspacePath
if ($sourceWorkspacePath -and (Test-Path $sourceWorkspacePath)) {
  if ($WorkspaceMode -eq "Copy") {
    $targetWorkspacePath = Join-Path $targetProfileDir ("Workspaces\" + $resolvedName)
    Write-Host "Copying workspace into isolated folder '$targetWorkspacePath'..."
    New-Item -ItemType Directory -Force -Path $targetWorkspacePath | Out-Null
    robocopy $sourceWorkspacePath $targetWorkspacePath /MIR /XD node_modules .gradle build dist /NFL /NDL /NJH /NJS /NC /NS | Out-Null
    if ($LASTEXITCODE -ge 8) { throw "robocopy failed copying workspace (exit code $LASTEXITCODE)." }
    icacls $targetWorkspacePath /grant "${TargetUsername}:(OI)(CI)F" /T /Q | Out-Null
  } else {
    Write-Host "Granting '$TargetUsername' shared read/write access to '$sourceWorkspacePath'..."
    # Standard Windows users have SeChangeNotifyPrivilege (bypass traverse checking), so we only ACL the target repo folder itself (never ancestor profile dirs).
    icacls $sourceWorkspacePath /grant "${TargetUsername}:(OI)(CI)M" /Q | Out-Null

    # Avoid Git "dubious ownership" errors when TargetUsername runs git inside SourceUser's repo
    if (Test-Path (Join-Path $sourceWorkspacePath ".git")) {
      $gitSafePath = ($sourceWorkspacePath -replace '\\', '/')
      $targetGitConfig = Join-Path $targetProfileDir ".gitconfig"
      $existingGitCfg = if (Test-Path $targetGitConfig) { Get-Content $targetGitConfig -Raw } else { "" }
      if ($existingGitCfg -notmatch [Regex]::Escape($gitSafePath)) {
        Add-Content -Path $targetGitConfig -Value "`n[safe]`n`tdirectory = $gitSafePath`n" -Encoding UTF8
        icacls $targetGitConfig /grant "${TargetUsername}:F" /Q | Out-Null
      }
    }
  }
}

# 2. Write target project JSON (rewriting folderUri if WorkspaceMode = Copy)
$targetProjectJson = Get-Content $projectFile.FullName -Raw | ConvertFrom-Json
if ($WorkspaceMode -eq "Copy" -and $targetWorkspacePath -and $targetProjectJson.projectResources -and $targetProjectJson.projectResources.resources.Count -gt 0) {
  $targetProjectJson.projectResources.resources[0].folderUri = Convert-WindowsPathToFileUri $targetWorkspacePath
}
$targetProjectFile = Join-Path $targetProjectsDir $projectFile.Name
$targetProjectJson | ConvertTo-Json -Depth 16 | Set-Content -Path $targetProjectFile -Encoding UTF8
Write-Host "Copied project config -> $targetProjectFile" -ForegroundColor Green

# 3. Optional global skills/rules/GEMINI.md (explicitly excluding all credential files)
if ($IncludeGlobalCustomizations) {
  foreach ($sub in @("config\skills", "config\rules")) {
    $src = Join-Path $sourceGeminiDir $sub
    $dst = Join-Path $targetGeminiDir $sub
    if (Test-Path $src) {
      Write-Host "Syncing global $sub..."
      New-Item -ItemType Directory -Force -Path $dst | Out-Null
      robocopy $src $dst /MIR /NFL /NDL /NJH /NJS /NC /NS | Out-Null
    }
  }
  $srcGeminiMd = Join-Path $sourceGeminiDir "GEMINI.md"
  if (Test-Path $srcGeminiMd) {
    Copy-Item -Force $srcGeminiMd (Join-Path $targetGeminiDir "GEMINI.md")
  }
}

# 4. Determine which sessions to copy (both Antigravity 2.0 and CLI/ACP)
$selectedSessions = @()
if ($SessionIds.Count -gt 0) {
  foreach ($sid in $SessionIds) {
    $found = $null
    foreach ($kind in @("antigravity-cli", "antigravity")) {
      $rootDir = Join-Path $sourceGeminiDir $kind
      $db = Join-Path $rootDir "conversations\$sid.db"
      $brain = Join-Path $rootDir "brain\$sid"
      if ((Test-Path $db) -or (Test-Path $brain)) {
        $found = [PSCustomObject]@{ Id = $sid; SourceKind = $kind; SourceRoot = $rootDir; HasDb = (Test-Path $db) }
        break
      }
    }
    if ($found) {
      $selectedSessions += $found
    } else {
      Write-Warning "Session '$sid' not found in antigravity or antigravity-cli."
    }
  }
} elseif ($LatestSessions -gt 0) {
  $selectedSessions = @($discovered | Select-Object -First $LatestSessions)
} else {
  $selectedSessions = $discovered
}

# Stop background task briefly while updating acp-sessions.json if -RestartTask is requested
$taskName = "PocketAgy-HeadlessHost-$TargetUsername"
$taskExists = $null -ne (Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue)
if ($RestartTask -and $taskExists) {
  Stop-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue
  Start-Sleep -Milliseconds 600
}

$copiedCount = 0
foreach ($sess in $selectedSessions) {
  $sid = $sess.Id
  Write-Host "Copying session '$sid' (from $($sess.SourceKind))..."

  foreach ($ext in @(".db", ".db-wal", ".db-shm")) {
    $srcDb = Join-Path $sess.SourceRoot "conversations\$sid$ext"
    if (Test-Path $srcDb) {
      Copy-Item -Force $srcDb (Join-Path $targetCliConvDir "$sid$ext")
    }
  }

  $srcBrain = Join-Path $sess.SourceRoot "brain\$sid"
  $dstBrain = Join-Path $targetCliBrainDir $sid
  if (Test-Path $srcBrain) {
    New-Item -ItemType Directory -Force -Path $dstBrain | Out-Null
    robocopy $srcBrain $dstBrain /MIR /NFL /NDL /NJH /NJS /NC /NS | Out-Null
    if ($LASTEXITCODE -ge 8) { Write-Warning "robocopy warning on brain '$sid' (exit $LASTEXITCODE)" }
  }

  $srcAnnot = Join-Path $sess.SourceRoot "annotations\$sid.pbtxt"
  if (Test-Path $srcAnnot) {
    Copy-Item -Force $srcAnnot (Join-Path $targetCliAnnotDir "$sid.pbtxt")
  }

  # Register session into Pocket Agy bridge's acp-sessions.json so it appears immediately on Android
  $effectiveCwd = if ($targetWorkspacePath) { $targetWorkspacePath } else { $targetProfileDir }
  $importArgs = @(
    $importHelper,
    "--store", $targetAcpStore,
    "--session-id", $sid,
    "--brain-dir", $targetCliBrainDir,
    "--project-id", $projectId,
    "--cwd", $effectiveCwd
  )
  & $nodeExe @importArgs
  if ($LASTEXITCODE -ne 0) {
    Write-Warning "import-acp-session.mjs returned exit code $LASTEXITCODE for session '$sid'."
  } else {
    $copiedCount += 1
  }
}

# Grant clean ownership/permissions to TargetUsername on everything copied
foreach ($dir in @($targetGeminiDir, $targetDataDir)) {
  if (Test-Path $dir) {
    icacls $dir /grant "${TargetUsername}:(OI)(CI)F" /T /Q | Out-Null
  }
}

if ($RestartTask -and $taskExists) {
  Write-Host "Restarting silent background task '$taskName'..."
  Start-ScheduledTask -TaskName $taskName
}

Write-Host ""
Write-Host "Sync complete!" -ForegroundColor Green
Write-Host "  Project   : $resolvedName ($projectId)"
Write-Host "  Workspace : $targetWorkspacePath (mode: $WorkspaceMode)"
Write-Host "  Sessions  : $copiedCount copied into $TargetUsername (agy-cli + acp-sessions.json)"
