# DroidFile Server web client

React + TypeScript authenticated browser file manager. The Android server
verifies HTTP Basic Authentication; credentials are not embedded in this
client bundle. The explorer retries its health check after temporary network
disconnections and refreshes the current file view when the server returns.

Run `npm install` and `npm run dev` from this directory.
