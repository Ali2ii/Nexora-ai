# Security Policy

## Supported Versions

Nexora AI is an actively developed project. Security fixes are applied to the latest `main` branch and the most recent tagged release.

| Version | Supported |
| --- | --- |
| 1.0.x (current) | Yes |
| Older snapshots / forks | No |

## Reporting a Vulnerability

**Please use GitHub Private Vulnerability Reporting.** Do not open a public issue, discussion, or pull request for a suspected vulnerability.

Report privately here:

<https://github.com/Ali2ii/Nexora-ai/security/advisories/new>

GitHub's private advisory flow lets us discuss, validate, and prepare a fix without exposing users. If the private reporting button is unavailable, open a **public issue with no technical details** asking the maintainers to enable private vulnerability reporting, and wait for a private channel before sharing specifics.

Please include, when possible:

- Affected version/commit and Android version/device.
- A clear description of the issue and its security impact.
- Reproduction steps or a minimal proof of concept.
- Whether the issue requires LAN access, a malicious model/document, a malicious app on the device, or physical access.
- Any suggested remediation.

Do not include real API keys, private documents, or other users' data. Replace secrets with obvious dummy values. This is a volunteer project; reports are handled on a best-effort basis, and coordinated disclosure is appreciated.

## Threat Model and Known Limitations

### LAN HTTP is cleartext by design in this release

Nexora AI's local server speaks **HTTP/1.1, not HTTPS**. This is an explicit trade-off for a self-hosted, local-network appliance:

- When **Allow Wi-Fi LAN Access (0.0.0.0)** is enabled, **Bearer tokens, prompts, completions, RAG queries, document text, and dashboard API calls travel over unencrypted HTTP** across the local Wi-Fi network.
- Anyone who can observe or intercept traffic on that network (for example, on an untrusted Wi-Fi network, a malicious access point, or a compromised router) may be able to read those tokens and prompts, or modify responses.
- **Use trusted private networks only** (for example, your own WPA2/WPA3 home or lab network). Keep LAN access disabled when you do not need it.
- Prefer the default loopback binding plus an authenticated tunnel such as `adb reverse` or an SSH port forward when you need remote access without exposing cleartext HTTP to the Wi-Fi segment.
- TLS termination, certificate pinning, and per-device transport encryption are candidates for a future release and are not present today.

The server binds to `127.0.0.1` by default. Enabling LAN access is an explicit user action in the app.

### Authentication and key storage

- API keys are generated with `SecureRandom` and verified against SHA-256 hashes.
- The plaintext key material is encrypted at rest with AES-256-GCM using a key held by `AndroidKeyStore`.
- The embedded dashboard URL is public on the server, but functional endpoints require a Bearer token by default. The QR code intentionally contains only the dashboard URL, never the API key.
- `/health` is intentionally unauthenticated and returns minimal liveness information.
- Prompt content logging is disabled by default. When enabled, prompts are written to the local Room log database and exposed through the authenticated `/api/logs` endpoint.

### Native code and untrusted files

- GGUF model files, PDFs, and downloaded content are treated as untrusted input. Native inference and PDF parsing run in the app process; a malicious file may crash the app or trigger memory-safety issues in third-party parsing code.
- Download models only from sources you trust, and verify checksums or signatures out of band when available.
- The app does not sandbox native parsing in a separate process in this release.

### No telemetry

This release does not include analytics, crash-reporting SDKs, Firebase, or cloud inference. Network access is used for user-initiated model downloads and for the local HTTP server.

## Safe Operation Checklist

- Keep `Allow Wi-Fi LAN Access` off unless you need it.
- On public or guest Wi-Fi, use loopback plus `adb reverse`/SSH forwarding instead of LAN binding.
- Use a unique API key per client and rotate keys you suspect were exposed.
- Do not enable prompt logging on shared devices.
- Keep the Android OS and the app updated.
- Treat model files from unofficial sources as executable code.

## Disclosure Policy

We aim to acknowledge valid reports, reproduce the issue, and publish a fixed release with credit when the reporter agrees. Please give us reasonable time to ship a fix before public disclosure. Thank you for helping keep Nexora AI users safe.
