# Pocket Agy — Remote Internet Access Guide

Pocket Agy connects over your local Wi-Fi (`http://192.168.1.6:7842`) by default. When you want secure remote access away from home (cellular / external Wi-Fi), put the host bridge behind an encrypted **HTTPS/WSS** tunnel—no raw router port-forwarding required.

> Android's [`network_security_config.xml`](../android/app/src/main/res/xml/network_security_config.xml) restricts cleartext HTTP/WS exclusively to private LAN addresses and enforces HTTPS/WSS for all external hostnames.

---

## Option 1: Tailscale Serve (Recommended — Private Tailnet Only)

1. Install [Tailscale](https://tailscale.com) on your Windows laptop and Android phone signed into the same tailnet.
2. Expose the local Pocket Agy bridge over automatic Tailscale HTTPS:
   ```powershell
   tailscale serve --bg 7842
   ```
3. Note your HTTPS URL from `tailscale serve status`, e.g.:
   ```text
   https://my-laptop.tail12345.ts.net
   ```
4. In **Pocket Agy → Settings → Host Connection**, paste that `https://...` URL into **Remote HTTPS URL** and switch the active profile between **LAN (`192.168.1.6`)** and **Remote (HTTPS)** with one tap.

---

## Option 2: Cloudflare Tunnel (Zero-Trust Public Hostname)

1. Install `cloudflared` on your laptop and create a named tunnel pointing to `http://127.0.0.1:7842`.
2. (Optional) Protect the hostname with Cloudflare Access or rely on Pocket Agy's SHA-256 per-device Bearer token authentication.
3. Enter your `https://pocket-agy.yourdomain.com` URL as **Remote HTTPS URL** in **Pocket Agy → Settings**.

---

## Security Checklist

- Keep `POCKET_AGY_PORT=7842` firewalled to **Private networks only** (`bridge/scripts/setup-firewall.ps1`).
- Never expose cleartext HTTP over the public internet.
- Revoke lost devices anytime via `DELETE /api/v1/devices/:deviceId`.
