<p align="center">
  <img src="assets/brand/warped-meteor-github.png" width="176" height="176" alt="Warped">
</p>

<h1 align="center">Warped for Android</h1>

<p align="center">A Cloudflare WARP client built on Aether.</p>

<p align="center">
  <a href="https://github.com/openwarpkit/warped/releases/latest"><img src="https://img.shields.io/github/v/release/openwarpkit/warped?label=Release&amp;color=f35e01" alt="Release"></a>
  <a href="https://github.com/openwarpkit/warped/releases"><img src="https://img.shields.io/github/downloads/openwarpkit/warped/total?label=Downloads" alt="Downloads"></a>
  <a href="https://github.com/openwarpkit/warped/actions/workflows/android-release.yml"><img src="https://img.shields.io/github/actions/workflow/status/openwarpkit/warped/android-release.yml?label=Build" alt="Build"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-4078c0" alt="License"></a>
</p>

<p align="center">
  <strong><a href="https://github.com/openwarpkit/warped/releases/latest">Download APK</a></strong> · <a href="README.md">Русская версия</a>
</p>

## Screenshots

| Tunnels | Tunnel editor |
| :---: | :---: |
| <a href="docs/screenshots/en/dark/tunnels.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/en/dark/tunnels.png"><img src="docs/screenshots/en/light/tunnels.png" width="224" alt="Tunnels"></picture></a><br><sub><a href="docs/screenshots/en/light/tunnels.png">Light</a> · <a href="docs/screenshots/en/dark/tunnels.png">Dark</a></sub> | <a href="docs/screenshots/en/dark/editor.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/en/dark/editor.png"><img src="docs/screenshots/en/light/editor.png" width="224" alt="Tunnel editor"></picture></a><br><sub><a href="docs/screenshots/en/light/editor.png">Light</a> · <a href="docs/screenshots/en/dark/editor.png">Dark</a></sub> |

<details>
<summary>More screenshots</summary>

| Subscriptions | Select server | Server selection |
| :---: | :---: | :---: |
| <a href="docs/screenshots/en/dark/subscriptions.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/en/dark/subscriptions.png"><img src="docs/screenshots/en/light/subscriptions.png" width="200" alt="Subscriptions"></picture></a><br><sub><a href="docs/screenshots/en/light/subscriptions.png">Light</a> · <a href="docs/screenshots/en/dark/subscriptions.png">Dark</a></sub> | <a href="docs/screenshots/en/dark/providers.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/en/dark/providers.png"><img src="docs/screenshots/en/light/providers.png" width="200" alt="Select server"></picture></a><br><sub><a href="docs/screenshots/en/light/providers.png">Light</a> · <a href="docs/screenshots/en/dark/providers.png">Dark</a></sub> | <a href="docs/screenshots/en/dark/servers.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/en/dark/servers.png"><img src="docs/screenshots/en/light/servers.png" width="200" alt="Server selection"></picture></a><br><sub><a href="docs/screenshots/en/light/servers.png">Light</a> · <a href="docs/screenshots/en/dark/servers.png">Dark</a></sub> |

| Split tunneling | Settings | Connection log |
| :---: | :---: | :---: |
| <a href="docs/screenshots/en/dark/split.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/en/dark/split.png"><img src="docs/screenshots/en/light/split.png" width="200" alt="Split tunneling"></picture></a><br><sub><a href="docs/screenshots/en/light/split.png">Light</a> · <a href="docs/screenshots/en/dark/split.png">Dark</a></sub> | <a href="docs/screenshots/en/dark/settings.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/en/dark/settings.png"><img src="docs/screenshots/en/light/settings.png" width="200" alt="Settings"></picture></a><br><sub><a href="docs/screenshots/en/light/settings.png">Light</a> · <a href="docs/screenshots/en/dark/settings.png">Dark</a></sub> | <a href="docs/screenshots/en/dark/log.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/en/dark/log.png"><img src="docs/screenshots/en/light/log.png" width="200" alt="Connection log"></picture></a><br><sub><a href="docs/screenshots/en/light/log.png">Light</a> · <a href="docs/screenshots/en/dark/log.png">Dark</a></sub> |

</details>

_The screenshots use sample data._

## Features

### Connecting to WARP

- Choose MASQUE or AmneziaWG when creating a tunnel. MASQUE supports HTTP/2 and HTTP/3. If you turn off obfuscation in an AmneziaWG profile, the tunnel list shows WireGuard.
- Five endpoint search modes, from turbo to ironclad. If you already know the endpoint, enter its IP address and port.
- Choose a DNS preset or enter your own IP addresses or DNS over HTTPS URL.
- SNI is now under Network. We removed the Advanced section. You can take screenshots of ordinary tunnel settings.

### Handshakes and subscriptions

- For the MASQUE HTTP/3 handshake over IPv4, choose Psiphon with a country code, a SOCKS5 or HTTP proxy, or a server from a subscription. After the handshake, traffic goes through WARP.
- Subscriptions and Psiphon now share one tab. For the handshake, tap Select server, then choose a provider and a server. Direct connections no longer show a handshake row.
- Built-in Xray supports VLESS, VMess, Trojan, Shadowsocks and Hysteria 2 links. Add a single server or a subscription, search by name and test latency for one server or the entire list.
- Warped can refresh subscriptions automatically and send your HWID to the provider. If a public GitHub list is unavailable, Warped tries mirrors, with up to five attempts including the original URL.

### Obfuscation and routing

- AmneziaWG offers presets and manual controls for Jc, Jmin, Jmax and I1–I5. You can save your settings as a preset.
- An entry tunnel set on a profile stays active until you disconnect. An entry tunnel set on a subscription disconnects after the handshake.
- Split tunneling has three modes. Route all apps through WARP, include only selected apps or exclude them.
- If the tunnel drops, you can block traffic for apps that use the VPN. On Wi-Fi, Warped automatically tries to reconnect.
- The tunnel list shows the handshake server, IP address, country flag and data usage.
- Settings now includes a log of the last 100 connection events. You can copy or clear it. It excludes keys, IP addresses and subscription URLs.

## Installation

Download an APK from the [latest release](https://github.com/openwarpkit/warped/releases/latest). If you’re unsure which architecture your device uses, choose `universal`.

| File · [v0.2](https://github.com/openwarpkit/warped/releases/tag/v0.2) | Devices |
| --- | --- |
| [`universal`](https://github.com/openwarpkit/warped/releases/download/v0.2/warped_0.2_universal.apk) | All supported devices |
| [`arm64-v8a`](https://github.com/openwarpkit/warped/releases/download/v0.2/warped_0.2_arm64-v8a.apk) | Most recent phones and tablets |
| [`armeabi-v7a`](https://github.com/openwarpkit/warped/releases/download/v0.2/warped_0.2_armeabi-v7a.apk) | 32-bit ARM devices |
| [`x86_64`](https://github.com/openwarpkit/warped/releases/download/v0.2/warped_0.2_x86_64.apk) | x86_64 devices and emulators |

[SHA256SUMS](https://github.com/openwarpkit/warped/releases/download/v0.2/SHA256SUMS) · [THIRD_PARTY_NOTICES.md](https://github.com/openwarpkit/warped/releases/download/v0.2/THIRD_PARTY_NOTICES.md)

- Minimum version · Android 10 (API 29)
- Target version · Android 17 (API 37)

## First connection

1. Open Tunnels, tap + and choose MASQUE or AmneziaWG.
2. Enter a name and save the tunnel.
3. Turn on the tunnel and approve the Android VPN request.

| Add tunnel |
| :---: |
| <a href="docs/screenshots/en/dark/type.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/en/dark/type.png"><img src="docs/screenshots/en/light/type.png" width="310" alt="Add tunnel"></picture></a><br><sub><a href="docs/screenshots/en/light/type.png">Light</a> · <a href="docs/screenshots/en/dark/type.png">Dark</a></sub> |

## Permissions and privacy

Android asks for permission to create a VPN. Warped stores encrypted profiles and subscriptions on your device. To display your IP address and country flag, Warped contacts Cloudflare through the tunnel.

When downloading a subscription, Warped sends the provider a device identifier (HWID), the operating system name and the device model. Warped omits these details when fetching public GitHub lists and their mirrors.

## Build from source

Clone `warped` and `warped-core` into the same parent directory. Install JDK 21, Python 3.11 or later, Android SDK 37.1 and NDK 28.2.13676358. The first build requires an internet connection.

```sh
git clone https://github.com/openwarpkit/warped.git
git clone https://github.com/openwarpkit/warped-core.git
cd warped
```

**Windows**

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

**Linux / macOS**

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

Without `warped-core`, debug builds use the stock Aether executable. Manual WireGuard obfuscation requires `warped-core`.

## Projects and licenses

[WG Tunnel](https://github.com/wgtunnel/android) · [Aether](https://github.com/CluvexStudio/Aether) · [warped-core](https://github.com/openwarpkit/warped-core) · [libXray](https://github.com/XTLS/libXray) · [Xray-core](https://github.com/XTLS/Xray-core)

[License](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md)
