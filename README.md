# Warped

Warped is an Android client for Cloudflare WARP. It builds on WG Tunnel and uses Aether for WireGuard and MASQUE. Servers imported from VPN subscriptions are used only for the HTTP/3 handshake.

## Build

For the full build, clone [warped-core](https://github.com/openwarpkit/warped-core) next to this repository. Install Python 3.11 or newer and Android NDK 28.2.13676358. On Windows x64, the build downloads Rust, Go and native build tools into `native/build`. The first build needs an internet connection.

Without the core checkout, debug builds use the stock Aether executable. Manual WireGuard obfuscation requires the native core.

Use JDK 21 and Android SDK 37.1. Run `./gradlew :app:assembleDebug :app:testDebugUnitTest` or `gradlew.bat :app:assembleDebug :app:testDebugUnitTest` on Windows.

## Credits

[WG Tunnel](https://github.com/wgtunnel/android) · [Aether](https://github.com/CluvexStudio/Aether) · [libXray](https://github.com/XTLS/libXray) · [Xray-core](https://github.com/XTLS/Xray-core)
