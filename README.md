# InfiGuard (v1.0.0) — Decentralized, Low-RAM Caller ID & Anti-Scam App (Mobile & Tablet)

## Highlights
- **Mobile & Tablet**: Adaptive Jetpack Compose UI for phones and 7"/10" tablets (cellular and Wi-Fi tablets).
- **Low-End Device Optimized**: R8 shrinking, 2 MiB Argon2id mode on `isLowRamDevice`, 128 KB L2-cache prefix gate, and 1.5 MB SQLite cache on low-RAM devices.
- **Policy & Law Compliant**: Zero restricted SMS/CallLog permissions, prominent Contacts disclosure, GDPR/DPDP delete/unlist controls, non-personalized AdMob test ads (`npa=1`) strictly inside `Activity` screens.
- **Zero-Touch Termux + GitHub Actions**: Run `bash termux_autopilot.sh` in Termux using your `ghp_` token to push, build, sign, and auto-download `InfiGuard-v1.0.0.zip` (or failure logs) to `/sdcard/Download/InfiGuard/InfiGuard-v1.0.0/`.
