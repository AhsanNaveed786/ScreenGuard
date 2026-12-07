# Part 2 project state summary

**Drop-in file tree.** Paths are relative to the Part 1 project root.

~~~text
NEW     ANDROID-SETUP.md
NEW     android/.gitignore
NEW     android/app/build.gradle
NEW     android/app/src/debug/AndroidManifest.xml
NEW     android/app/src/main/AndroidManifest.xml
NEW     android/app/src/main/java/com/familyguard/child/AdminReceiver.kt
NEW     android/app/src/main/java/com/familyguard/child/data/Api.kt
NEW     android/app/src/main/java/com/familyguard/child/data/Store.kt
NEW     android/app/src/main/java/com/familyguard/child/service/CallFilter.kt
NEW     android/app/src/main/java/com/familyguard/child/service/FamilyVpn.kt
NEW     android/app/src/main/java/com/familyguard/child/service/Management.kt
NEW     android/app/src/main/java/com/familyguard/child/service/Monitor.kt
NEW     android/app/src/main/java/com/familyguard/child/service/Sync.kt
NEW     android/app/src/main/java/com/familyguard/child/ui/LockActivity.kt
NEW     android/app/src/main/java/com/familyguard/child/ui/MainActivity.kt
NEW     android/app/src/main/java/com/familyguard/child/ui/Screen.kt
NEW     android/app/src/main/java/com/familyguard/child/util/Notices.kt
NEW     android/app/src/main/res/xml/device_admin.xml
NEW     android/build.gradle
NEW     android/gradle/wrapper/gradle-wrapper.jar
NEW     android/gradle/wrapper/gradle-wrapper.properties
NEW     android/gradle.properties
NEW     android/gradlew
NEW     android/gradlew.bat
NEW     android/settings.gradle
EDITED  app/main.py
EDITED  app/schemas.py
EDITED  app/static/dashboard.js
EDITED  app/static/index.html
EDITED  requirements.txt
~~~

**Endpoints used by the phone.** POST /pairing/claim starts a pairing. GET /device/policy retrieves rules and the current verifier. GET /device/commands/pending and POST /device/commands/{id}/result deliver and acknowledge actions. POST /device/heartbeat reports state. POST /device/recovery-events reports local recovery. Part 2 adds POST /device/unlock-request and POST /device/boot-report. The parent dashboard reads both event types through the existing GET /devices/{device_id}/events. ParentApi includes the Part 1 parent API signatures; no parent credentials are needed on the child. The complete Part 1 inventory is at the top of this guide.

**Key classes.** MainActivity handles pairing, setup and status. Monitor, Push and PollWorker call Sync. ApiService and RetrofitClient implement authenticated networking. Store and Verifier manage credentials, outage timing and recovery. CommandExecutor dispatches actions. Management, LockActivity and AdminReceiver implement owner management and kiosk entry/exit. FamilyVpn handles internet pause. CallFilter applies call rules. BootReceiver handles reboot and recovery reporting.

**Verification record.** The original PostgreSQL smoke test passed with the updated backend. Separate HTTP tests decoded a generated QR, matched the 12-character pairing code for recovery against the stored verifier, confirmed parent identity and checked that repeated unlock requests produce one dashboard event. Kotlin source was parsed by ktfmt. Gradle distribution download was blocked in the build environment. APK compilation, real FCM and every Android device acceptance test remain unverified. No live backend URL has been deployed.

| Order | Device acceptance check | Expected observation on the disposable test device | Result here |
|---|---|---|---|
| 1 | Provision, protect, allow uninstall, release | DPM shows no owner, Uninstall is available. Cancel uninstall, reprovision the same installation. | Unrun |
| 2 | Enter kiosk, test Emergency call while offline and over keyguard | System dialer opens, no live emergency call placed. Re-enter kiosk for each variant. | Unrun |
| 3 | Try PIN, Home and Recents; then reboot | PIN/Home/Recents leave managed mode active until an exit. Reboot ends the session because the elapsed clock resets. Reboot persistence is outside this variant. | Unrun |
| 4 | Disconnect network, enter saved code | Kiosk and restrictions release locally. On reconnect one recovery event appears. | Unrun |
| 5 | Enter five wrong codes and restart the app | Cooldown persists. Test subsequent groups for one-hour and six-hour tiers. The local release button remains available. | Unrun |
| 6 | Enable two-minute setting, sync, lock and disconnect | While awake the phone releases after about two minutes. Wake the phone to check expiry after sleep. | Unrun |
| 7 | Approve VPN, queue INTERNET_BLOCK, LOCK and UNLOCK | Normal app traffic pauses, FamilyGuard can still fetch UNLOCK, and command history reflects the observed result. | Unrun |
