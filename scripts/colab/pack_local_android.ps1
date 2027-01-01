param(
    [string]$OutZip = "android-local-src.zip"
)

$ErrorActionPreference = "Stop"
$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..\..")
$AndroidDir = Join-Path $RepoRoot "android"
$OutPath = Join-Path $RepoRoot $OutZip

if (-not (Test-Path $AndroidDir)) {
    throw "android/ directory not found at $AndroidDir"
}

$StageDir = Join-Path ([System.IO.Path]::GetTempPath()) ("pocketagy-stage-" + [Guid]::NewGuid().ToString("N"))
$StageAndroid = Join-Path $StageDir "android"
New-Item -ItemType Directory -Force -Path $StageAndroid | Out-Null

try {
    # Copy android/ excluding build outputs, Gradle caches, and local.properties
    robocopy $AndroidDir $StageAndroid /E /XD build .gradle .cxx /XF local.properties *.apk *.aab /NFL /NDL /NJH /NJS /NC /NS | Out-Null
    if ($LASTEXITCODE -ge 8) {
        throw "robocopy failed with exit code $LASTEXITCODE"
    }

    if (Test-Path $OutPath) { Remove-Item -Force $OutPath }
    Compress-Archive -Path $StageAndroid -DestinationPath $OutPath -CompressionLevel Optimal
    $sizeMb = [Math]::Round((Get-Item $OutPath).Length / 1MB, 2)
    Write-Host "Packed local android/ -> $OutPath ($sizeMb MB)"
}
finally {
    if (Test-Path $StageDir) { Remove-Item -Recurse -Force $StageDir }
}
