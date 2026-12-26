# Requires Administrator privileges.
# Opens TCP port 7842 for Pocket Agy Bridge on Private networks only (home LAN).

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

$lanIp = (Get-NetIPAddress -AddressFamily IPv4 -InterfaceAlias "Wi-Fi*","Ethernet*" -ErrorAction SilentlyContinue |
  Where-Object { $_.IPAddress -notlike "169.254.*" } |
  Select-Object -First 1 -ExpandProperty IPAddress)
if (-not $lanIp) { $lanIp = "<your-laptop-lan-ip>" }
Write-Host "Done! Verify from phone browser: http://${lanIp}:$Port/health"
