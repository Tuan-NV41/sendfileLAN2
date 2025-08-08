# sendfileLAN2 (Android → PC over LAN with TLS + QR pairing)

- Android app (Kotlin, AndroidX) builds on CI (AGP 8.5 + Kotlin 1.9.24).
- PC receiver (Python FastAPI) serves HTTPS with self‑signed cert and generates a QR that embeds the server cert (base64), URL and one-time token.
- Android scans QR, trusts the provided cert (custom TrustStore), pairs, then uploads files/folders over HTTPS.