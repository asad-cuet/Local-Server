# DroidFile Server

DroidFile Server is a Flutter Android app with a native Kotlin HTTP server,
SAF-backed storage access, and a React browser file manager.

## HTTP server milestone

The Android background service listens on port `8080`, bound only to the
phone's active private Wi-Fi IPv4 address. The server starts automatically
when the app opens and Wi-Fi is available, and it monitors Wi-Fi availability
and address changes while Android keeps the service running. Returning to the
app triggers a native listener health check and recovery. The dashboard shows
the IP, URL, server status, and controls to start and stop the service.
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
- `GET /api/v1/camera/status`
- `POST /api/v1/camera/session` (WebRTC offer; returns the answer and session ID)
- `GET` and `POST /api/v1/camera/session/{id}/candidates` (ICE exchange)
- `DELETE /api/v1/camera/session/{id}` (stop and release the camera session)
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

## Live Camera

Live Camera is an explicit, authenticated, foreground-only video stream:

1. Keep the Android app open and the file server running.
2. In the app dashboard, tap **Enable Live Camera** and grant Android's camera
   permission. The app shows a visible live status while a browser is connected.
3. Open the authenticated server page on a computer on the same Wi-Fi and
   choose **Live Camera**. Select the front or rear camera and a 480p, 720p, or
   1080p target, then press **Start stream**.
4. Press **Stop stream** in the browser or **Disable Live Camera** in the app
   to release CameraX. Changing camera or quality takes effect with **Apply
   settings**.

CameraX `ImageAnalysis` frames are converted to WebRTC video frames. Offer,
answer, and ICE candidate exchange use authenticated `/api/v1/camera` endpoints
on port 8080; video itself travels directly over WebRTC, not as REST image
requests. No audio is captured, no third-party streaming or relay service is
used, and video is not stored. WebRTC uses local ICE candidates only, so the
viewer and phone need a network that permits direct peer-to-peer UDP traffic.
Requested resolutions fall back to a supported camera size when necessary.

The Android camera permission is requested only after the user taps **Enable
Live Camera**. Streaming can start only after that opt-in and an explicit
browser **Start stream** action. Moving the Android app to the background
stops the session and releases the camera; returning to the app requires
enabling it again. The OS camera privacy indicator remains active while frames
are captured.

Background camera capture is intentionally unsupported. Android requires
camera access from the foreground to be visible to the user; reliable capture
after the app leaves the foreground would require a camera-type foreground
service with the applicable foreground-service permissions and a persistent
notification. This app does not add that service or notification.

## Run and test

1. Connect the Android phone and Windows PC to the same Wi-Fi network.
2. Install and launch the app. The server starts automatically when Wi-Fi is
   available; **Start Server** can also enable it after a manual stop.
3. Use the dashboard's access URL in Windows Chrome.
4. Enter the credentials above when Chrome prompts.
5. To test the health route, open `http://<phone-ip>:8080/health` in Chrome.
   It should return `{"status":"ok","service":"DroidFile Server"}`.
6. Tap **Stop Server** to shut down the listener and release port `8080`.
   A manual stop disables automatic recovery until **Start Server** is tapped.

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

The server uses a regular, non-foreground Android `Service`; it does not create
notifications or notification channels. Wi-Fi network callbacks monitor
connectivity and trigger an idempotent health check/rebind. Recovery attempts
use bounded exponential backoff; network changes and returning to the app
trigger a fresh attempt. A healthy existing DroidFile listener on port `8080`
is reused rather than bound a second time.

The dashboard offers an optional, disabled-by-default **Auto-start after
reboot** setting. When enabled and the server has not been manually disabled,
the boot receiver makes a best-effort attempt to start the regular service and
wait for Wi-Fi.

Android may restrict or stop ordinary background services after the app leaves
the foreground. If Android terminates the whole process, the service is
`START_NOT_STICKY`; automatic recovery is attempted when the app is opened
again, but a notification-free app cannot guarantee execution while suspended
or after process termination. Android or a device manufacturer may also block
boot/background service startup. No foreground service or notifications are
used, and WorkManager is not used because a persistent HTTP listener is not a
bounded background job.

The app does not request notification permission or fall back to a foreground
service. On launch it removes the legacy server notification and channel from
older app versions. The server requires an active Wi-Fi connection with a
private IPv4 address. File access is granted by the Android folder picker and
does not use broad `MANAGE_EXTERNAL_STORAGE` access.


http://192.168.1.xxx:8080/