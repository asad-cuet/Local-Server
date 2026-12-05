# DroidFile Server

DroidFile Server is a Flutter Android app with a native Kotlin HTTP server and
a React browser-client scaffold.

## HTTP server milestone

The Android foreground service listens on port `8080`, bound only to the
phone's active private Wi-Fi IPv4 address. The Flutter dashboard shows the IP,
URL, server status, and a QR code, with controls to start and stop the service.
This milestone serves only `/` and `/health`; it does not browse or modify
files.

Both routes require HTTP Basic Authentication:

- Username: `local-server`
- Password: `local404`

The server compares credentials natively and does not include them in the web
page or URL. Browser traffic uses local HTTP, which does not encrypt credentials
or content. Use a trusted Wi-Fi network and do not expose this server to the
public internet.

## Run and test

1. Connect the Android phone and Windows PC to the same Wi-Fi network.
2. Install and launch the app, then tap **Start Server**.
3. Use the dashboard's access URL in Windows Chrome, or scan the QR code.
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

Run the browser client scaffold:

```powershell
cd web
npm install
npm run dev
npm run build
```

## Android permissions and current limits

The server uses Internet and network-state permissions plus a
`connectedDevice` foreground service. Android may require notification access
for the ongoing service notification to appear in the notification shade. The
server requires an active Wi-Fi connection with a private IPv4 address.
