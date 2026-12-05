# DroidFile Server

DroidFile Server is a Flutter Android app with a native Kotlin HTTP server,
SAF-backed storage access, and a React browser file manager.

## HTTP server milestone

The Android foreground service listens on port `8080`, bound only to the
phone's active private Wi-Fi IPv4 address. The Flutter dashboard shows the IP,
URL, server status, and controls to start and stop the service.
The server serves the bundled browser file manager at `/`, exposes `/health`,
and provides authenticated file APIs under `/api/v1`.

Both routes require HTTP Basic Authentication:

- Username: `local-server`
- Password: `local404`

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
2. Install and launch the app, then tap **Start Server**.
3. Use the dashboard's access URL in Windows Chrome.
4. Enter the credentials above when Chrome prompts.
5. To test the health route, open `http://<phone-ip>:8080/health` in Chrome.
   It should return `{"status":"ok","service":"DroidFile Server"}`.
6. Tap **Stop Server** to shut down the listener and release port `8080`.

If port `8080` is already occupied on the Wi-Fi interface, the dashboard shows
an error instead of reporting the server as running.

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

The server uses Internet and network-state permissions plus a
`connectedDevice` foreground service. Android may require notification access
for the ongoing service notification to appear in the notification shade.
Optional **Auto-start after reboot** is disabled by default and requires
notifications to be allowed. Android or a device manufacturer may prevent
automatic startup; if so, open the app and start the server manually. The
service waits for Wi-Fi after a reboot, but automatic startup is not guaranteed.
The server requires an active Wi-Fi connection with a private IPv4 address.
File access is granted by the Android folder picker and does not use broad
`MANAGE_EXTERNAL_STORAGE` access.
