# Requires Administrator privileges.
# Opens TCP port 7842 for Pocket Agy Bridge on Private networks only (e.g. home LAN 192.168.1.0/24).

param(
  [int]$Port = 7842,
  [string]$RuleName = "Pocket Agy Bridge (LAN)"
)

$existing = Get-NetFirewallRule -DisplayName $RuleName -ErrorAction SilentlyContinue
if ($existing) {
  Write-Host "Firewall rule '$RuleName' already exists. Updating port to $Port (Private profile)..."
  Remove-NetFirewallRule -DisplayName $RuleName
}

New-NetFirewallRule `
  -DisplayName $RuleName `
  -Direction Inbound `
  -Action Allow `
  -Protocol TCP `
  -LocalPort $Port `
  -Profile Private `
  -Description "Allows Pocket Agy Android app on private LAN Wi-Fi to reach the local host bridge."

Write-Host "Done! Verify from phone browser: http://192.168.1.6:$Port/health"
