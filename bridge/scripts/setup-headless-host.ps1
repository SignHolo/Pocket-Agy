# Requires Administrator privileges.
# Sets up an isolated local Windows user + silent Session-0 auto-startup Scheduled Task
# for Pocket Agy Bridge running headless Antigravity CLI (`agy acp`) on demand.
#
# Usage (from an elevated PowerShell prompt):
#   .\bridge\scripts\setup-headless-host.ps1
#   .\bridge\scripts\setup-headless-host.ps1 -Username AgyMobile -Port 7843 -AdvertiseHost 192.168.1.6
#   .\bridge\scripts\setup-headless-host.ps1 -UpdateOnly
#   .\bridge\scripts\setup-headless-host.ps1 -Uninstall

[CmdletBinding()]
param(
  [string]$Username = "AgyMobile",
  [int]$Port = 7843,
  [string]$AdvertiseHost = "192.168.1.6",
  [int]$AcpIdleTimeoutMs = 300000,
  [string]$SourceAgyDir = "",
  [switch]$UpdateOnly,
  [switch]$Uninstall
)

$ErrorActionPreference = "Stop"

function Assert-Administrator {
  $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
  $principal = New-Object Security.Principal.WindowsPrincipal($identity)
  if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw "Please run this script from an Administrator PowerShell window."
  }
}

Assert-Administrator

$taskName = "PocketAgy-HeadlessHost-$Username"
$firewallRuleName = "Pocket Agy Headless Host ($Username - TCP $Port)"
$bridgeSourceDir = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$nodeExe = (Get-Command node.exe -ErrorAction Stop).Source

if ($Uninstall) {
  Write-Host "Removing scheduled task '$taskName' and firewall rule '$firewallRuleName'..."
  if (Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue) {
    Stop-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue
    Unregister-ScheduledTask -TaskName $taskName -Confirm:$false
  }
  if (Get-NetFirewallRule -DisplayName $firewallRuleName -ErrorAction SilentlyContinue) {
    Remove-NetFirewallRule -DisplayName $firewallRuleName
  }
  Write-Host "Uninstalled task and firewall rule. (Local user '$Username' and its files were left intact.)"
  exit 0
}

if (-not (Test-Path (Join-Path $bridgeSourceDir "dist\index.js"))) {
  throw "Bridge is not built yet. Run 'pnpm --dir bridge build' first."
}

$existingUser = Get-LocalUser -Name $Username -ErrorAction SilentlyContinue
$passwordPlain = $null

if (-not $UpdateOnly) {
  $securePass = Read-Host -AsSecureString "Enter password for local Windows user '$Username' (used by Task Scheduler for silent background startup)"
  $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($securePass)
  try {
    $passwordPlain = [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr)
  } finally {
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
  }
  if ([string]::IsNullOrWhiteSpace($passwordPlain)) {
    throw "Password cannot be empty (Windows Task Scheduler requires a non-empty password for silent Session-0 background tasks)."
  }

  if (-not $existingUser) {
    Write-Host "Creating standard local Windows user '$Username'..."
    New-LocalUser `
      -Name $Username `
      -Password $securePass `
      -FullName "Pocket Agy Headless Host" `
      -Description "Pocket Agy headless CLI host" `
      -PasswordNeverExpires `
      -UserMayNotChangePassword | Out-Null
    Add-LocalGroupMember -Group "Users" -Member $Username -ErrorAction SilentlyContinue
  } else {
    Write-Host "Local user '$Username' already exists; updating password & ensuring Users group membership..."
    Set-LocalUser -Name $Username -Password $securePass -PasswordNeverExpires $true
    Add-LocalGroupMember -Group "Users" -Member $Username -ErrorAction SilentlyContinue
  }
} elseif (-not $existingUser) {
  throw "Local user '$Username' does not exist. Run without -UpdateOnly first."
}

$userProfileDir = "C:\Users\$Username"
if (-not (Test-Path $userProfileDir)) {
  Write-Host "Initializing Windows user profile folder for '$Username'..."
  $cred = New-Object System.Management.Automation.PSCredential(
    "$env:COMPUTERNAME\$Username",
    (ConvertTo-SecureString $passwordPlain -AsPlainText -Force)
  )
  # Brief non-interactive process with LoadUserProfile triggers Windows to create C:\Users\<Username> + NTUSER.DAT
  $proc = Start-Process -FilePath "cmd.exe" -ArgumentList "/c exit 0" -Credential $cred -LoadUserProfile -WindowStyle Hidden -PassThru
  $proc.WaitForExit()
}

if (-not (Test-Path $userProfileDir)) {
  throw "Failed to initialize profile directory '$userProfileDir'."
}

# Deploy agy CLI binary for the dedicated user (copying current user's official agy install if needed)
$targetAgyDir = Join-Path $userProfileDir "AppData\Local\agy"
$targetAgyExe = Join-Path $targetAgyDir "bin\agy.exe"
if ([string]::IsNullOrWhiteSpace($SourceAgyDir)) {
  $SourceAgyDir = Join-Path $env:LOCALAPPDATA "agy"
}
if ((Test-Path (Join-Path $SourceAgyDir "bin\agy.exe")) -and (-not (Test-Path $targetAgyExe) -or $UpdateOnly)) {
  Write-Host "Syncing official agy CLI into '$targetAgyDir'..."
  New-Item -ItemType Directory -Force -Path $targetAgyDir | Out-Null
  robocopy $SourceAgyDir $targetAgyDir /MIR /NFL /NDL /NJH /NJS /NC /NS | Out-Null
  if ($LASTEXITCODE -ge 8) {
    throw "robocopy failed syncing agy CLI (exit code $LASTEXITCODE)."
  }
}

# Deploy self-contained bridge runtime into the dedicated user's profile
$deployDir = Join-Path $userProfileDir "pocket-agy-bridge"
$dataDir = Join-Path $userProfileDir ".pocket-agy-data"
New-Item -ItemType Directory -Force -Path $deployDir, (Join-Path $deployDir "scripts"), $dataDir | Out-Null

if (Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue) {
  Write-Host "Stopping existing background task '$taskName' before updating files..."
  Stop-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue
  Start-Sleep -Milliseconds 800
}

Write-Host "Deploying built bridge runtime to '$deployDir'..."
Copy-Item -Force (Join-Path $bridgeSourceDir "package.json") (Join-Path $deployDir "package.json")
if (Test-Path (Join-Path $bridgeSourceDir "pnpm-lock.yaml")) {
  Copy-Item -Force (Join-Path $bridgeSourceDir "pnpm-lock.yaml") (Join-Path $deployDir "pnpm-lock.yaml")
}
Copy-Item -Force (Join-Path $bridgeSourceDir "scripts\run-headless-bridge.mjs") (Join-Path $deployDir "scripts\run-headless-bridge.mjs")

robocopy (Join-Path $bridgeSourceDir "dist") (Join-Path $deployDir "dist") /MIR /NFL /NDL /NJH /NJS /NC /NS | Out-Null
if ($LASTEXITCODE -ge 8) { throw "robocopy failed syncing dist/ (exit code $LASTEXITCODE)." }

# Install clean, standalone production dependencies via npm (never hard-links into another user's pnpm store)
$targetNodeModules = Join-Path $deployDir "node_modules"
if (Test-Path $targetNodeModules) {
  Remove-Item -Recurse -Force $targetNodeModules
}
Write-Host "Installing standalone production dependencies via npm (--omit=dev)..."
$npmCmd = (Get-Command npm.cmd -ErrorAction Stop).Source
Push-Location $deployDir
try {
  & $npmCmd install --omit=dev --no-audit --no-fund | Out-Null
  $npmExit = $LASTEXITCODE
} finally {
  Pop-Location
}
if ($npmExit -ne 0) {
  throw "Failed to install production dependencies into '$deployDir' (exit code $npmExit)."
}

# Write bridge.env on initial setup (preserve customizations on -UpdateOnly)
$envFilePath = Join-Path $deployDir "bridge.env"
if (-not $UpdateOnly -or -not (Test-Path $envFilePath)) {
  $envLines = @(
    "POCKET_AGY_HOST=0.0.0.0",
    "POCKET_AGY_ADVERTISE_HOST=$AdvertiseHost",
    "POCKET_AGY_PORT=$Port",
    "POCKET_AGY_LOG_LEVEL=info",
    "POCKET_AGY_DEFAULT_ENGINE=acp",
    "POCKET_AGY_ACP_IDLE_TIMEOUT_MS=$AcpIdleTimeoutMs",
    "POCKET_AGY_LAZY_WARMUP=true",
    "ANTIGRAVITY_EXECUTABLE_DATA_DIR=$dataDir"
  )
  Set-Content -Path $envFilePath -Value $envLines -Encoding UTF8
}

# Ensure the dedicated user owns and can read/write its bridge, data, and agy directories
foreach ($dir in @($deployDir, $dataDir, $targetAgyDir)) {
  if (Test-Path $dir) {
    icacls $dir /grant "${Username}:(OI)(CI)F" /T /Q | Out-Null
  }
}

# Open Private LAN firewall port
if (Get-NetFirewallRule -DisplayName $firewallRuleName -ErrorAction SilentlyContinue) {
  Remove-NetFirewallRule -DisplayName $firewallRuleName
}
New-NetFirewallRule `
  -DisplayName $firewallRuleName `
  -Direction Inbound `
  -Action Allow `
  -Protocol TCP `
  -LocalPort $Port `
  -Profile Private `
  -Description "Allows Pocket Agy Android app on private LAN to reach the isolated headless bridge." | Out-Null

# Register zero-flicker Session-0 Windows Scheduled Task (runs node.exe directly, no cmd.exe/powershell.exe)
if (-not $UpdateOnly) {
  Write-Host "Registering silent auto-startup Scheduled Task '$taskName'..."
  $launcherScript = Join-Path $deployDir "scripts\run-headless-bridge.mjs"
  $action = New-ScheduledTaskAction `
    -Execute $nodeExe `
    -Argument "`"$launcherScript`"" `
    -WorkingDirectory $deployDir

  $trigger = New-ScheduledTaskTrigger -AtStartup
  $settings = New-ScheduledTaskSettingsSet `
    -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries `
    -StartWhenAvailable `
    -Hidden `
    -ExecutionTimeLimit ([TimeSpan]::Zero) `
    -RestartCount 3 `
    -RestartInterval (New-TimeSpan -Minutes 1) `
    -MultipleInstances IgnoreNew

  Register-ScheduledTask `
    -TaskName $taskName `
    -Action $action `
    -Trigger $trigger `
    -Settings $settings `
    -User "$env:COMPUTERNAME\$Username" `
    -Password $passwordPlain `
    -RunLevel Limited `
    -Force | Out-Null

  # Ensure task is hidden & non-interactive (LogonType Password => Session 0, zero window flicker)
  $task = Get-ScheduledTask -TaskName $taskName
  $task.Settings.Hidden = $true
  Set-ScheduledTask -InputObject $task -User "$env:COMPUTERNAME\$Username" -Password $passwordPlain | Out-Null
} else {
  Start-ScheduledTask -TaskName $taskName
}

Write-Host ""
Write-Host "============================================================" -ForegroundColor Green
Write-Host "Pocket Agy Headless Host setup complete!" -ForegroundColor Green
Write-Host "============================================================" -ForegroundColor Green
Write-Host "  Windows User : $Username"
Write-Host "  Bridge Dir   : $deployDir"
Write-Host "  Data Dir     : $dataDir"
Write-Host "  Bridge URL   : http://${AdvertiseHost}:${Port}/pair"
Write-Host "  Task Name    : $taskName (Session-0 silent auto-startup, zero CMD flicker)"
Write-Host "  ACP Idle Cap : ${AcpIdleTimeoutMs}ms (auto-sleeps agy.exe when idle)"
Write-Host ""
if (-not $UpdateOnly) {
  Write-Host "NEXT STEPS (one-time OAuth sign-in for your 2nd Google account):" -ForegroundColor Yellow
  Write-Host "  1. Run this command to sign into your 2nd Google account (use an Incognito browser tab for the URL):"
  Write-Host "     runas /profile /user:$Username `"$targetAgyExe login --no-browser`"" -ForegroundColor Cyan
  Write-Host "  2. Start the silent background host right now (it will auto-start on every future boot):"
  Write-Host "     Start-ScheduledTask -TaskName `"$taskName`"" -ForegroundColor Cyan
  Write-Host "  3. Verify from your browser or phone:"
  Write-Host "     http://${AdvertiseHost}:${Port}/health" -ForegroundColor Cyan
  Write-Host "     http://${AdvertiseHost}:${Port}/pair" -ForegroundColor Cyan
}
