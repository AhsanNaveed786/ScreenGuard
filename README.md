# FamilyGuard · university submission

## Part 2 project state summary

Part 2 supplied the FastAPI/PostgreSQL dashboard and a visible Kotlin child app with pairing, FCM/polling, managed Lock Task, local release, offline recovery, a VPN and call rules. PostgreSQL tests passed. APK compilation, Android acceptance tests and a public deployment were pending. The original Part 2 file tree, endpoint inventory and verification record are in [the saved Part 2 summary](docs/PART2-STATE.md).

## Install this version

The archive is a complete project. Extract it into a fresh directory or merge its contents into the Part 2 root containing requirements.txt, app/ and android/. It contains full source files. Existing local credentials stay in your own environment. If updating an installation paired over HTTP, release it and sync with the old server before migrating.

1. Create a Neon project and database. In Connect copy the PostgreSQL connection URI with TLS settings intact. Create a Render Python web service from this source. Use build command `pip install -r requirements.txt`, start command `python -m uvicorn app.main:app --host 0.0.0.0 --port $PORT` and health path `/health`.
2. Set DATABASE_URL and a persistent JWT_SECRET in Render. Generate a secret once using `python -c "import secrets; print(secrets.token_urlsafe(48))"`. Use Render's environment dashboard, avoid printing secrets in logs and restrict access to deployment settings. A secret rotation invalidates JWTs and current pairing codes. Store Firebase Admin JSON as a Render secret file and set FIREBASE_CREDENTIALS_PATH to its mounted path. Leave it unset for polling-only tests.
3. The bundled dashboard uses the API's origin. On Render the server reads RENDER_EXTERNAL_URL for CORS. For a custom dashboard origin set DASHBOARD_ORIGIN to the single exact HTTPS origin. Multiple or wildcard origins are rejected. Prefer the same origin for the bundled page. Use the HTTPS URL on both phones and browsers. The service uses HSTS for requests identified as HTTPS. Configure forwarded headers only from the trusted hosting proxy.
4. Verify the assigned HTTPS URL, /health and /docs from mobile data. Open android/ in Android Studio. For FCM add your Android google-services.json. Set the actual backend origin during pairing or prefill it with FG_BACKEND_ORIGIN at build time. All Android build variants require HTTPS.
5. Follow [Android setup](ANDROID-SETUP.md), [signed release instructions](docs/RELEASE.md), [acceptance tests](docs/ACCEPTANCE.md) and [15 viva answers](docs/VIVA.md).

For local backend development on Windows, run these commands from the root. Use the local browser for API exercises. A phone requires a reachable HTTPS server with a valid trusted certificate.

~~~powershell
py -3.11 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
$env:DATABASE_URL = Read-Host 'Neon connection URI'
$env:JWT_SECRET = .\.venv\Scripts\python.exe -c "import secrets;print(secrets.token_urlsafe(48))"
.\.venv\Scripts\python.exe -m uvicorn app.main:app --reload
~~~

[Render TLS](https://render.com/docs/tls) · [Render environment variables](https://render.com/docs/environment-variables) · [Neon connection guide](https://neon.com/docs/get-started/connect-neon)

## Architecture

~~~mermaid
flowchart TD
    P["Parent dashboard"] -->|HTTPS and JWT| A["FastAPI on Render"]
    A -->|commands and event history| D["Neon PostgreSQL"]
    A -->|sync hint| F["Firebase Messaging"]
    F --> K["Android child app"]
    K -->|authenticated polling and results| A
    K --> V["Local VPN"]
    K --> C["Call screening"]
    K --> M["Device management"]
~~~

One parent owns one or more devices. A six-digit, expiring pairing code binds a phone to its parent. Each command, rule and notification log belongs to one device. The server keeps commands during a disconnect. The phone uploads observed outcomes and its local recovery events on reconnect.

## Implementation and feature inventory

| Feature | Behavior |
|---|---|
| Parent dashboard | Register, sign in, view battery/presence/last contact, pair by code or QR, manage rules, issue commands, inspect history and activity, rotate recovery codes and unlink eligible devices. |
| Command delivery | FCM wakes the client. The visible service polls at roughly 30-second intervals; a separate heartbeat check targets 60 seconds. Failed sync backs off to five minutes. WorkManager provides deferred retries. Doze, processing time and server cold starts affect timing. |
| VPN | FamilyGuardVpnService, registered as FamilyVpn for installed-component compatibility, establishes IPv4/IPv6 default routes and discards packets in memory. Its foreground notification says “Internet blocked by parent”. FamilyGuard and installed Google Play services use the underlying network. |
| Reboot | An acknowledged VPN request is persisted. After first unlock, visible supervision and successful authenticated synchronization, the app checks queued changes before restoring a requested pause. Recovery and UNBLOCK clear the request. Kiosk releases when reboot makes the old elapsed-time baseline unreliable. |
| Calls | FamilyGuardCallScreeningService uses the OS-selected role and cached device-specific rules. The phone responds locally. Opted-in reporting records rejected eligible numbers with their occurrence times. |
| Notifications | NotifyHandler uses the high-importance parent-message channel, checks permission/channel state, posts using a stable command ID, stores local history, and acknowledges the result. The backend records the message and outcome in NotificationLog. |
| Visible reliability | ControlForegroundService runs under the original Monitor component name. Optional battery settings are user-controlled. An ordinary admin-removal request returns a clear system warning; during supervision, it schedules an expedited event report. Delivery depends on Android scheduling and connectivity. |
| Durable reports | Local encrypted history retains 200 entries. A separate encrypted outbox retains up to 500 pending activity reports, retries with exponential backoff and counts entries displaced at capacity. The server deduplicates UUIDs per device. Recovery and command-result journals are separate. |
| Managed features | Device Owner enables uninstall block/allow, explicit release and managed Lock Task after a verified owner release. Local release and emergency-dialer access are visible. Supported device restriction is blocking additional users. The device's PIN stays under Android control. |
| Offline recovery | One-time-display pairing recovery code, versioned rotations, salted PBKDF2 verifier, persistent escalation after incorrect attempts, local recovery notification and outage-based release. |
| Authentication and security | Bcrypt passwords, eight-hour parent JWTs, hashed high-entropy device tokens, owner-scoped reads/writes, HTTPS, strict dashboard origin, static same-origin assets, device-token revocation, and database-backed rate windows. |

## Security, privacy and consent

The person using the phone sees FamilyGuard's launcher entry, setup screens, ongoing notification, reported controls, activity history and local release options. Explain the controls together before pairing. Call reporting has a separate on-device opt-in and can be disabled in Permission setup. Turning it off removes queued call reports. An already transmitted or in-flight report may reach the server. Call-mode enforcement can continue without sharing numbers. The app does not collect contact lists, allowed-call histories, audio, browsing histories or packet contents.

The paired parent sees the phone's state, configured call rules, command outcomes, submitted recovery/admin events, parent message text and any opted-in blocked calls. Timestamps for call events come from the device. Render processes API traffic, Neon stores application records, and optional Firebase carries a registration token and generic sync hints. Local history disappears when app data is removed or the phone is re-paired. Server records have no automatic age-based deletion job in this release. Release active controls, let the phone confirm its state, then unlink to delete device-owned rows and invalidate the token. Provider backups have separate retention rules.

Phone credentials, recovery verifier, call-rule cache, history and report queue use EncryptedSharedPreferences backed by Android Keystore. Auto-backup is disabled. Only boot/session flags and timing metadata needed for recovery use device-protected preferences. The encryption protects stored values and cannot protect an already compromised or unlocked running app. The AndroidX API is deprecated; future migration must transfer existing records and verify decryption before removing old keys. The dashboard stores its JWT in localStorage as in Part 1. Its eight-hour expiry, text-only rendering of user data and dashboard CSP reduce exposure; an XSS compromise could still read the token. Sign out after using a shared computer. [Android storage API](https://developer.android.com/reference/androidx/security/crypto/EncryptedSharedPreferences)

Login limits use both peer and account counters. Registration, pairing-code issuance and pairing claims have additional limits. A proxy deployment must preserve a trustworthy client identity. The database checks device ownership even when CORS is configured. The API stores a device token digest; deleting the device makes future authenticated requests fail. No production key, token, keystore or service-account file belongs in this archive.

## Limitations and future work

- Android only. API 26+ supports the base app. This implementation selects the call-screening role on API 29+. Android determines which calls reach it. Contacts, emergency calls, withheld numbers, VoIP apps, number presentation and OEM handling can affect coverage.
- Device Owner provisioning needs a clean, eligible device without accounts, including a prior Google account still present, or a conflicting management profile. Use a snapshot/spare phone. A manually sideloaded app cannot guarantee enforcement through safe mode, bootloader changes, recovery or a factory reset. Behavior varies across Android builds and enterprise enrollment systems.
- VPN protection covers routed traffic for eligible apps and excludes FamilyGuard and Google Play services. It is not an always-on lockdown VPN. Startup, reboot, revoked consent, competing VPNs and OEM background restrictions can create gaps. No packet bytes are saved. Battery exemptions remain optional.
- Android controls admin callbacks. A Device Owner, ADB, OS removal path or OEM UI may not generate an ordinary removal-request callback. An offline device cannot alert the dashboard immediately. Local attempt reports identify a request, not proof of successful removal.
- Poll and heartbeat intervals are targets. A sleeping free server, suspended process, force stop or loss of data service can delay commands. A device snapshot and an actual phone test are required before claiming release readiness.
- Future work includes measured latency on multiple OEMs, automated emulator tests, server retention settings, encrypted-store migration, signed release verification in CI, short-lived browser sessions using HttpOnly cookies, and privacy-preserving aggregates for activity reporting.

## Final project state summary

**Deployment URLs.** No public Render, Neon or Firebase deployment was provisioned or verified. The local backend defaults to http://127.0.0.1:8000. After deployment the dashboard is at the assigned HTTPS origin, Swagger at /docs, and readiness at /health. Neon uses a private credentialed connection URI; keep it out of the submission.

**Test status.** PostgreSQL integration tests passed for concurrent pairing, authorization, all command types, verifier rotation, redelivery, duplicate results, recovery cancellation, call/admin reports, event visibility and revocation. QR decoding, pairing verifier agreement, unlock-request and boot-event deduplication passed. Local trusted TLS tests passed for HTTPS, HSTS, exact-origin CORS and login/pairing throttling. Kotlin files were parsed and formatted. The Gradle distribution download failed before Android compilation. No APK, signing fingerprint, live FCM result or hardware acceptance pass is claimed. Device checks and expected evidence are in docs/ACCEPTANCE.md.

**API inventory**

| Access | Methods and paths |
|---|---|
| Public frontend | GET /, GET /static/{path}, GET /health |
| Public API documentation | GET /openapi.json, GET /docs, GET /redoc, GET /docs/oauth2-redirect |
| Parent authentication | POST /auth/register, POST /auth/login, GET /auth/me (JWT) |
| Pairing | POST /pairing/code (parent JWT), POST /pairing/claim (one-time code) |
| Parent devices | GET /devices, GET /devices/{device_id}, DELETE /devices/{device_id} |
| Parent commands | POST and GET /devices/{device_id}/commands |
| Parent rules | GET and POST /devices/{device_id}/call-rules; PUT and DELETE /devices/{device_id}/call-rules/{rule_id} |
| Parent events and recovery | GET /devices/{device_id}/events, POST /devices/{device_id}/recovery-code |
| Device sync | GET /device/policy, GET /device/commands/pending, POST /device/commands/{command_id}/result, POST /device/heartbeat |
| Device events | POST /device/activity, POST /device/recovery-events, POST /device/boot-report, POST /device/unlock-request |

**Source tree** follows. The feature table above covers the complete implemented feature set. Android component class names in the manifest remain compatible with Part 2 installations.

~~~text
FamilyGuard/
  .gitignore
  android/
    .gitignore
    app/
      build.gradle
      src/
        debug/
          AndroidManifest.xml
        main/
          AndroidManifest.xml
          java/
            com/
              familyguard/
                child/
                  AdminReceiver.kt
                  data/
                    Api.kt
                    Journal.kt
                    Store.kt
                  service/
                    CallFilter.kt
                    FamilyVpn.kt
                    Management.kt
                    Monitor.kt
                    NotifyHandler.kt
                    ReportWorker.kt
                    Sync.kt
                  ui/
                    LockActivity.kt
                    MainActivity.kt
                    Screen.kt
                  util/
                    Notices.kt
          res/
            xml/
              device_admin.xml
    build.gradle
    gradle/
      wrapper/
        gradle-wrapper.jar
        gradle-wrapper.properties
    gradle.properties
    gradlew
    gradlew.bat
    settings.gradle
  ANDROID-SETUP.md
  app/
    config.py
    fcm.py
    main.py
    models.py
    schemas.py
    security.py
    static/
      dashboard.js
      index.html
      style.css
  docs/
    ACCEPTANCE.md
    PART2-STATE.md
    RELEASE.md
    VIVA.md
  README.md
  requirements.txt
  tests/
    security_smoke.py
    smoke.py
~~~
