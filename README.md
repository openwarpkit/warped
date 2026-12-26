# Warped

Warped is an Android client for Cloudflare WARP. It builds on WG Tunnel and uses Aether for WireGuard and MASQUE. Servers imported from VPN subscriptions are used only for the HTTP/3 handshake.

## Build

Use JDK 21 and Android SDK 37.1. Run `./gradlew :app:assembleDebug :app:testDebugUnitTest` or `gradlew.bat :app:assembleDebug :app:testDebugUnitTest` on Windows.

## Credits

[WG Tunnel](https://github.com/wgtunnel/android) · [Aether](https://github.com/CluvexStudio/Aether) · [libXray](https://github.com/XTLS/libXray) · [Xray-core](https://github.com/XTLS/Xray-core)
