# DroidFile Server

DroidFile Server is a Flutter Android app with a native Kotlin HTTP server,
SAF-backed storage access, and a React browser file manager.

## HTTP server milestone

The native Android foreground service owns the HTTP listener on port `8080`,
independently of Flutter's `MainActivity`. It binds only to the phone's active
private Wi-Fi IPv4 address and monitors Wi-Fi availability and address changes.
The dashboard reports native service/listener health, Wi-Fi state, recovery
status, and the current IP, URL, and port.
The server serves the bundled browser file manager at `/`, exposes `/health`,
and provides authenticated file APIs under `/api/v1`.

Both routes require HTTP Basic Authentication:

- Username: `local-server@404`
- Password: `local@#$500`

The server compares credentials natively and does not include them in the web
page or URL. Browser traffic uses local HTTP, which does not encrypt credentials
or content. Use a trusted Wi-Fi network and do not expose this server to the
public internet.

## Shared storage access

Before browsing files, open the Android app and choose **Choose shared folder**.
Android's Storage Access Framework asks the user to grant access to a folder;
the grant is persisted across app restarts. The server can access only that
folder and its descendants. Choosing the shared-storage root exposes folders
such as DCIM, Pictures, Movies, Music, Documents, and Download when present.
Android/data and other restricted app-private directories are not exposed.

The browser shows a read-only state if Android grants read access without write
access. Re-select the folder in the app if its grant is revoked.

## Browser file manager and API

Open the dashboard's access URL in Chrome and authenticate with the credentials
above. The browser UI supports folder navigation, breadcrumbs, search, sorting,
grid/list views, file details, downloads, uploads, folder creation, rename,
copy, move, and delete. Delete asks for confirmation. Large file uploads and
downloads are streamed; downloads support single HTTP byte ranges.

The authenticated API includes:

- `GET /api/v1/storage/status`
- `GET /api/v1/files/list?path=&offset=0&limit=100&sort=newest`
- `GET /api/v1/files/info?path=`
- `GET /api/v1/files/search?q=&sort=newest`
- `GET /api/v1/files/download?path=`
- `GET /api/v1/files/thumbnail?path=&size=256`
- `GET /api/v1/files/preview?path=` (inline image preview)
- `POST /api/v1/files/upload?path=&name=` (raw file body)
- `POST /api/v1/files/create-folder` (`{"path":"","name":"New folder"}`)
- `POST /api/v1/files/rename` (`{"path":"old-name","name":"new-name"}`)
- `POST /api/v1/files/copy` and `POST /api/v1/files/move`
  (`{"source":"file","destination":"folder"}`)
- `DELETE /api/v1/files/delete` (`{"path":"file"}`)

All paths are relative to the selected SAF folder and are resolved through the
document provider; they are not unrestricted filesystem paths.
The `sort` value can be `newest`, `oldest`, `name-asc`, `name-desc`, `largest`,
or `smallest`. Sorting is applied before pagination, keeps folders before files,
and uses the original modification timestamps reported by the Android document
provider.

## Run and test

1. Connect the Android phone and Windows PC to the same Wi-Fi network.
2. Install and launch the app. The server is enabled by default and starts
   while Calculator is open; **Start Server** enables it again after a manual
   stop. Enable **Keep File Server running in the background** and
   **Auto-start after reboot** in the dashboard for background operation.
3. Use the dashboard's access URL in Windows Chrome.
4. Enter the credentials above when Chrome prompts.
5. To test the health route, open `http://<phone-ip>:8080/health` in Chrome.
   It should return `{"status":"ok","service":"DroidFile Server"}`.
6. Tap **Stop Server** to shut down the listener and release port `8080`.
   A manual stop    disables service recovery and reboot restoration until **Start Server** is
   tapped again.

If another listener occupies port `8080`, the app first checks its authenticated
health endpoint. A healthy DroidFile listener is reused; an unrecognized or
unhealthy listener is reported as a port conflict and is not replaced.

Run the Flutter checks and Android build:

```powershell
flutter pub get
flutter test
flutter analyze
flutter build apk --debug
```

Build or work on the browser client:

```powershell
cd web
npm install
npm run build
npm run lint
```

The Android Gradle `preBuild` task runs the web production build and packages
its output into the APK, so rebuild the Android app after changing the browser
client. The standalone Vite dev server is not connected to the phone's SAF API.

## Android permissions and current limits

The server runs in a native foreground service with one ongoing notification
and a **Stop Server** action. It uses Android's `connectedDevice` foreground
service type because it serves file transfers to external devices over the
local network; it does not claim camera, location, or other unrelated types.
The foreground service owns the single listener, performs authenticated HTTP
health probes, rejects unrecognized port-8080 listeners, and closes its socket
before rebinding. Wi-Fi/network changes and listener failures use serialized
reconciliation with bounded exponential backoff.

The dashboard offers **Keep File Server running in the background**,
**Auto-start after reboot**, and **Recover after Wi-Fi reconnects** settings.
Preferences are stored in Android `SharedPreferences`. Reboot restoration is
disabled by default and attempted only when auto-start is enabled and the
server has not been manually stopped. Disabling background operation stops the
service when Calculator leaves the foreground.

Android may still stop a foreground service, delay boot broadcasts, or restrict
startup because of user force-stop, battery saver, app standby, or manufacturer
policies. Android 12+ restricts background foreground-service starts; boot
startup is an OS exemption subject to type-specific rules, and Android 15+
does not permit boot receivers to start several foreground-service types such
as `dataSync`. This listener uses `connectedDevice`, not `dataSync`, to avoid
the Android 15 data-sync time limit and boot ban. Android 14+ requires the
foreground-service type permission and Android 13+ notification permission.
If notification permission is denied, Android still manages the foreground
service notification in system UI, but it may not appear in the notification
drawer. The dashboard reports permission state and offers a permission prompt.

Automatic startup is best-effort, not guaranteed. On the connected HONOR
MTN-NX1 (Android API 37), a real reboot with default HONOR launch management
left the service unavailable for three minutes. System logs reported
`HwMtmBroadcastResourceManager: BootProxy ... com.example.droidfileserver :
don't meet cpuload`. After allowing manual startup, a second reboot started
the foreground service and port `8080` in about 45 seconds without opening
Calculator. HONOR still logged its boot-proxy delay.

On HONOR/MagicOS, open **Settings > Apps > Calculator > Power usage details >
Launch settings**, turn off **Manage automatically**, and enable
**Auto-launch**, **Secondary launch**, and **Run in background**. Menu names
vary by software version. Then start the server once from Calculator and
repeat the reboot test. The app records the Android boot count and reports
when boot startup has not yet been observed; opening Calculator starts and
reconciles the server. Android cannot override a manufacturer policy that
suppresses or delays the receiver.

A force-stopped app generally cannot receive boot broadcasts until the user
launches it again. Swiping Calculator from recents is not a force-stop; the
foreground service should remain active. Opening the dashboard also requests
a fresh native health reconciliation. Android 16's job quotas do not apply to
this service because it does not use JobScheduler or WorkManager, but normal
OS and vendor process-management policies still apply.

Inspect native diagnostics with:

```powershell
adb logcat -s CalculatorServer
adb shell dumpsys activity services com.example.droidfileserver
adb shell cat /proc/net/tcp6
```

The server requires an active Wi-Fi connection with a private IPv4 address.
File access is granted by the Android folder picker and does not use broad
`MANAGE_EXTERNAL_STORAGE` access. Camera access/streaming is not part of this
file server; switching to another app does not stop the native service.


http://192.168.1.xxx:8080/

https://drive.google.com/file/d/18ujthI-NAGyg26IzGlEi1V5glZbNRWTG/view?usp=sharing