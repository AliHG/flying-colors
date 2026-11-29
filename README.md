# Flying Colors

A local-first personal ledger for Android.

- Package/application ID: `com.alihg.flyingcolors`
- Encrypted SQLCipher/Room database; key held by the Android Keystore
- Accounts, categories, income/expense entries, and reversals (posted entries are never edited or deleted)
- Every write (entry, balance change, audit event) happens in one database transaction
- Optional app lock (fingerprint, face or screen lock)
- Password-encrypted backup and restore through the system file picker
- No SMS, telemetry/logging, joint accounting, or general network features

## TODO

- **Built-in Google Drive backup** (Google sign-in + Drive upload). Deferred for now. Backups can already be saved to Google Drive by choosing it in the file picker's save screen.
- Currency rates as an optional, isolated module.

## Building

Requires JDK 17 (or 21) for Gradle; not Java 25.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot'
.\gradlew.bat assembleDebug testDebugUnitTest
```

GitHub Actions builds a debug APK on every push to `main`.
