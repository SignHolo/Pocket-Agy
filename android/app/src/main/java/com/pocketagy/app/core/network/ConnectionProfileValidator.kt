package com.pocketagy.app.core.network

import java.net.URI

enum class ConnectionProfile {
    LAN,
    REMOTE,
}

/**
 * Validates and normalizes a Remote (Tailscale Serve / Cloudflare Tunnel) HTTPS Bridge URL.
 * Cleartext HTTP is rejected to match Android network_security_config.xml.
 */
fun validateRemoteHttpsUrl(rawUrl: String): Result<String> {
    val trimmed = rawUrl.trim().trimEnd('/')
    if (trimmed.isEmpty()) {
        return Result.failure(IllegalArgumentException("Enter a Remote HTTPS URL (e.g. https://laptop.tailnet.ts.net)."))
    }
    if (trimmed.any { it.isWhitespace() }) {
        return Result.failure(IllegalArgumentException("Remote URL must not contain spaces."))
    }
    val uri = runCatching { URI(trimmed) }.getOrElse {
        return Result.failure(IllegalArgumentException("Invalid URL format."))
    }
    val scheme = uri.scheme?.lowercase()
    if (scheme != "https") {
        return Result.failure(
            IllegalArgumentException("Remote access requires HTTPS (e.g. Tailscale Serve or Cloudflare Tunnel)."),
        )
    }
    val host = uri.host
    if (host.isNullOrBlank()) {
        return Result.failure(IllegalArgumentException("Remote URL must include a valid hostname."))
    }
    val normalized = "https://${trimmed.substringAfter("://")}"
    return Result.success(normalized)
}
