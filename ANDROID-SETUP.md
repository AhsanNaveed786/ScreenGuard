# Android setup and system permissions

1. Open the android folder in Android Studio. Install Android SDK Platform 34, Build Tools 34.0.0, Platform Tools and JDK 17. Use the Gradle wrapper supplied in the project.
2. Create a Firebase Android app named com.familyguard.child inside the backend’s Firebase project. Download its real google-services.json into android/app/ and sync Gradle. Polling-only builds can omit this file.
3. Build a debug APK with .\gradlew.bat :app:assembleDebug from android/. Install with adb install -r app/build/outputs/apk/debug/app-debug.apk. Signed release instructions are in docs/RELEASE.md.
4. On the HTTPS dashboard generate a pairing code and save the separate 12-character recovery code. On the phone enter the actual HTTPS backend origin or use the prefilled build origin. Scan the QR or type the six digits. The QR only carries the pairing code. Use manual entry if Play services scanning is unavailable.
5. Review each setup screen. The phone user can explicitly opt in to recording and sharing blocked-call numbers and times. Start visible supervision and confirm a heartbeat in the parent dashboard.

| Capability | User action and Android behavior |
|---|---|
| Visible notifications | Android 13+ asks for POST_NOTIFICATIONS. Earlier releases use system notification settings. Disabling supervision notifications prompts local release when the running monitor detects it. |
| VPN | Approve Android’s VpnService.prepare dialog. FamilyVpn retains the installed component name and delegates to FamilyGuardVpnService. BIND_VPN_SERVICE protects the service. Android allows one active VPN per user. |
| Call screening | On Android 10+ choose FamilyGuard through ROLE_CALL_SCREENING. BIND_SCREENING_SERVICE protects Telecom’s binding. API 26–28 can run pairing, notifications and VPN, but this client declines non-off call modes there. No READ_CALL_LOG, READ_CONTACTS, recording or SMS permission. |
| Foreground operation | The monitor and VPN declare foreground service permissions and specialUse types for target 34. Both have visible notifications. Android may limit background starts, especially after a force stop. |
| Direct boot | RECEIVE_BOOT_COMPLETED and the direct-boot receiver handle session cleanup. Credentials and call details use credential-protected storage after first unlock. |
| Management | System-guarded Device Admin receiver declares force-lock. LockActivity uses managed Lock Task. REQUEST_DELETE_PACKAGES opens system uninstall confirmation. |
| Optional battery exemption | Home → Battery settings requests ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS. The user decides in system UI. Continue without an exemption if preferred. |

**Manufacturer settings.** Names depend on firmware and language. Look in the app’s battery or startup settings. On Xiaomi check Background autostart and battery saver. On Oppo and Vivo check Auto launch or background activity permissions. On Samsung check Background usage limits and Sleeping/Deep sleeping apps. Keep changes specific to FamilyGuard. An exemption does not guarantee exact background timing or restart a force-stopped app. [Android background restrictions](https://developer.android.com/develop/background-work/background-tasks/bg-work-restrictions) · [Device-specific references](https://dontkillmyapp.com/)

## 4. Provision a disposable Device Owner test device

Start with a fresh emulator and a snapshot. Use a single primary user with no accounts, work profile or existing device owner. On a physical spare phone, enable Developer options and USB debugging and accept the computer's authorization prompt. Install the APK before running DPM. Pair the app and start visible supervision.

~~~text
adb devices
adb shell dpm set-device-owner com.familyguard.child/.AdminReceiver
adb shell dpm list-owners
~~~

Some older Android builds lack list-owners. Use adb shell dumpsys device_policy and inspect the Device Owner entry. Regular Device Admin activation alone cannot provision Device Owner.

| Symptom | Check |
|---|---|
| unauthorized / no devices | Unlock the phone, authorize the host and verify data-capable USB and the Windows OEM driver. |
| Unknown admin | Verify the installed package with adb shell pm path com.familyguard.child. Install the correct APK and use the receiver name above. |
| Accounts, extra users, existing owner or provisioned-device error | Use the disposable clean snapshot and provision before signing into an account. Keep an enrolled personal or company phone out of this test. |
| Xiaomi / Oppo / Vivo variant refuses setup | Check Developer options and the device's displayed USB debugging or install authorization prompt. Exact labels and eligibility depend on ROM and model. |
| Samsung managed device refuses setup | Check existing work profile or enterprise ownership with the administrator. A clean emulator provides a reproducible baseline. |

[Android dedicated device cookbook](https://developer.android.com/work/dpc/dedicated-devices/cookbook) · [Android USB setup](https://developer.android.com/studio/run/device)

## 5. Verify release before testing Lock Task

In the dashboard send UNINSTALL_BLOCK. Verify the phone reports protection. Send UNINSTALL_ALLOW and verify it clears. Next send RELEASE_DEVICE_OWNER. Confirm the row finishes, adb shell dpm list-owners shows no owner, and Settings → Apps → FamilyGuard makes Uninstall available. To preserve the release-verification flag, cancel the uninstall confirmation, then use the same adb provisioning command on the same test installation. The app requires one observed successful owner release before LOCK. If you uninstall and reinstall it, repeat this test. This check establishes an exit before you restrict navigation. A visible local Release Device Owner button also works offline. Android's clearDeviceOwnerApp API is deprecated and intended for development use.


Pairing is bound to its origin. When upgrading an old HTTP installation, release controls and sync with the old backend before replacing the APK. On the new version choose Pair with a different server. It releases locally and clears legacy HTTP pairing without transmitting its token over HTTP. Redeem a new code from HTTPS.
