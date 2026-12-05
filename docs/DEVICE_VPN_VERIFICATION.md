# Real-Device VPN Verification — ProxyPulse

Read-only procedure for verifying the genuine sing-box tunnel on a physical
Android device. CI only proves the code **builds**; this proves the VPN actually
connects and routes traffic. Do not claim VPN works until every step below is
observed on a real handset.

## 1. Prerequisites

- A physical Android device, **API 24 (Android 7) or newer**. Emulators cannot
  exercise `VpnService` TUN routing reliably.
- The debug APK from CI run `47450569365` artifact
  `ProxyPulse-debug-and-reports`, or build locally:
  ```bash
  ./gradlew :app:assembleDebug
  # output: app/build/outputs/apk/debug/app-debug.apk
  ```
- `adb` on PATH (Android platform-tools).
- One working proxy config to import. Supported protocols (see
  `ProxyUriParser.kt` / the `domain/parser` package): VLESS, VMess, Trojan,
  Shadowsocks, ShadowsocksR, SOCKS5, Hysteria2, TUIC, and Telegram MTProto.
- A URL/network you can use as an end-to-end reachability check.

> Package under test: `com.aistudio.proxypulse.vxkmqp` (`versionName 1.0`,
> `versionCode 1`). This is an AI-Studio placeholder id — confirm you install the
> build you just tested before drawing conclusions.

## 2. Install

```bash
adb devices                 # confirm the device is attached and authorized
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm list packages | findstr proxypulse
# expected: package:com.aistudio.proxypulse.vxkmqp
```

## 3. Grant the VPN permission

Android gates every `VpnService` behind a one-time system consent dialog
(`VpnService.prepare()` in `AndroidVpnServiceController.kt`).

1. Launch the app: `adb shell monkey -p com.aistudio.proxypulse.vxkmqp 1`
2. Start the first connection from the Home screen.
3. A system dialog titled “Connection request” appears. **Tap OK.**
   - Cancelling it leaves `prepare()` returning a non-null intent, and the
     connect will not proceed.

`adb logcat` should show no `SecurityException` from `ProxyVpnService`.

## 4. Connect and observe the foreground service

`ProxyVpnService` runs as a **foreground service** with
`foregroundServiceType="specialUse"` and posts a persistent notification via
`VpnNotificationHelper`.

1. Pick a server and connect (Home screen), or use the Quick Settings tile
   `ProxyQuickSettingsTileService`, or the home-screen widget
   `ProxyPulseWidgetProvider`.
2. Verify the foreground notification appears and reflects the state.
3. Confirm the service is alive:
   ```bash
   adb shell dumpsys activity services com.aistudio.proxypulse.vxkmqp | findstr ProxyVpnService
   ```

## 5. Verify the TUN interface exists

The tunnel is configured from `TunConfigPlan.kt` (address, routes, DNS,
MTU, optional per-app split tunnel).

```bash
adb shell ip addr show tun0
adb shell ip route
adb shell settings get global http_proxy    # should normally be :0 (VPN, not proxy)
```

Expect a `tun0` interface with the configured address and a default-ish route
pointing at it while connected.

## 6. End-to-end traffic check (the real test)

`TunnelHealthMonitor` probes through OkHttp to decide Healthy/Degraded, but
**independently confirm real traffic**. Prefer a check from a browser on the
device; if your build has `curl`/`wget` (toybox on newer Android), you can also
use the shell:

```bash
adb shell "curl -s https://api.ipify.org || wget -qO- https://api.ipify.org"
```

- Compare against the device IP with the VPN **off** — they must differ if the
  proxy exit is remote.
- In a browser on the device, load a site and confirm it renders.

If neither `curl` nor `wget` is present, use a browser and an IP-echo site, or
`adb shell dumpsys connectivity` to inspect the active network.

## 7. AutoSwitch / TunnelHealthMonitor behavior

`TunnelHealthMonitor` marks the tunnel `Degraded` after consecutive probe
failures and can trigger AutoSwitch.

1. Connect to a deliberately **dead** server (wrong port / unreachable host).
2. Watch the notification/state transition to Degraded.
3. Confirm AutoSwitch either moves to a healthy server or surfaces the failure
   through `ProxyCore.observeUnexpectedVpnExit()`.

## 8. Disconnect and cleanup

1. Disconnect from the app / tile / widget.
2. Confirm cleanup:
   ```bash
   adb shell ip addr show tun0    # tun0 gone
   adb shell dumpsys activity services com.aistudio.proxypulse.vxkmqp
   ```
   The foreground service and notification must be gone
   (`stopForegroundAndCancelNotification()` cancels the observer job and the
   notification).
3. Force-stop and relaunch; confirm no stale state.

## 9. Sign-off checklist

| Check | Expected | Pass |
|---|---|---|
| Install | package present | ☐ |
| VPN permission dialog | appears once, OK | ☐ |
| Foreground notification | visible while connected | ☐ |
| `tun0` interface | present with configured address | ☐ |
| Routes | point at tun0 | ☐ |
| External IP | matches proxy exit | ☐ |
| Browser page load | renders | ☐ |
| Dead-server → Degraded / AutoSwitch | observed | ☐ |
| Disconnect cleanup | tun0 + notification gone | ☐ |

Record actual observations next to each row. Only after all rows pass may the
VPN be described as working on-device.

## 10. If something fails

- **No permission dialog / connect does nothing:** check `logcat` for
  `VpnService`/`SecurityException`; confirm `prepare()` path is reached.
- **Notification missing on Android 13+:** POST_NOTIFICATIONS is requested;
  verify the notification permission is granted.
- **tun0 present but no traffic:** the config (address/routes/DNS) or the
  upstream server may be wrong — capture the generated sing-box config and
  validate with `sing-box check`.
- **Degraded never recovers / never triggers AutoSwitch:** capture
  `TunnelHealthMonitor` probe URL and results via `logcat`.