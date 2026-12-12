# NEITL Rear

Minimalist monospace/terminal companion for the **Xiaomi 17 Pro / 17 Pro Max** secondary rear display (*Magic Back Screen*) under HyperOS.

## Security Model
- **Locked bootloader & no root required:** uses [Shizuku](https://github.com/RikkaApps/Shizuku) (`UID 2000` shell binder) to launch `RearActivity` on the secondary `displayId`.
- **Zero network surface:** intentionally declares **no `android.permission.INTERNET`**, `allowBackup="false"`, and `usesCleartextTraffic="false"`.
- **Strict argument validation:** component targets are validated before process invocation.

## Build & Test
```bash
./gradlew testDebugUnitTest lintDebug assembleRelease
```
