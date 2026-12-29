<p align="center">
  <img src="assets/brand/warped-meteor-github.png" width="176" height="176" alt="Warped">
</p>

<h1 align="center">Warped для Android</h1>

<p align="center">Клиент Cloudflare WARP на базе Aether.</p>

<p align="center">
  <a href="https://github.com/openwarpkit/warped/releases/latest"><img src="https://img.shields.io/github/v/release/openwarpkit/warped?label=Release&amp;color=f35e01" alt="Release"></a>
  <a href="https://github.com/openwarpkit/warped/releases"><img src="https://img.shields.io/github/downloads/openwarpkit/warped/total?label=Downloads" alt="Downloads"></a>
  <a href="https://github.com/openwarpkit/warped/actions/workflows/android-release.yml"><img src="https://img.shields.io/github/actions/workflow/status/openwarpkit/warped/android-release.yml?label=Build" alt="Build"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-4078c0" alt="License"></a>
</p>

<p align="center">
  <strong><a href="https://github.com/openwarpkit/warped/releases/latest">Скачать APK</a></strong> · <a href="README_EN.md">English version</a>
</p>

## Скриншоты

| Туннели | Редактор туннеля |
| :---: | :---: |
| <a href="docs/screenshots/ru/dark/tunnels.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/ru/dark/tunnels.png"><img src="docs/screenshots/ru/light/tunnels.png" width="224" alt="Туннели"></picture></a><br><sub><a href="docs/screenshots/ru/light/tunnels.png">Светлая</a> · <a href="docs/screenshots/ru/dark/tunnels.png">Тёмная</a></sub> | <a href="docs/screenshots/ru/dark/editor.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/ru/dark/editor.png"><img src="docs/screenshots/ru/light/editor.png" width="224" alt="Редактор туннеля"></picture></a><br><sub><a href="docs/screenshots/ru/light/editor.png">Светлая</a> · <a href="docs/screenshots/ru/dark/editor.png">Тёмная</a></sub> |

<details>
<summary>Ещё скриншоты</summary>

| Подписки | Выбрать сервер | Выбор сервера |
| :---: | :---: | :---: |
| <a href="docs/screenshots/ru/dark/subscriptions.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/ru/dark/subscriptions.png"><img src="docs/screenshots/ru/light/subscriptions.png" width="200" alt="Подписки"></picture></a><br><sub><a href="docs/screenshots/ru/light/subscriptions.png">Светлая</a> · <a href="docs/screenshots/ru/dark/subscriptions.png">Тёмная</a></sub> | <a href="docs/screenshots/ru/dark/providers.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/ru/dark/providers.png"><img src="docs/screenshots/ru/light/providers.png" width="200" alt="Выбрать сервер"></picture></a><br><sub><a href="docs/screenshots/ru/light/providers.png">Светлая</a> · <a href="docs/screenshots/ru/dark/providers.png">Тёмная</a></sub> | <a href="docs/screenshots/ru/dark/servers.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/ru/dark/servers.png"><img src="docs/screenshots/ru/light/servers.png" width="200" alt="Выбор сервера"></picture></a><br><sub><a href="docs/screenshots/ru/light/servers.png">Светлая</a> · <a href="docs/screenshots/ru/dark/servers.png">Тёмная</a></sub> |

| Раздельное туннелирование | Настройки | Журнал подключений |
| :---: | :---: | :---: |
| <a href="docs/screenshots/ru/dark/split.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/ru/dark/split.png"><img src="docs/screenshots/ru/light/split.png" width="200" alt="Раздельное туннелирование"></picture></a><br><sub><a href="docs/screenshots/ru/light/split.png">Светлая</a> · <a href="docs/screenshots/ru/dark/split.png">Тёмная</a></sub> | <a href="docs/screenshots/ru/dark/settings.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/ru/dark/settings.png"><img src="docs/screenshots/ru/light/settings.png" width="200" alt="Настройки"></picture></a><br><sub><a href="docs/screenshots/ru/light/settings.png">Светлая</a> · <a href="docs/screenshots/ru/dark/settings.png">Тёмная</a></sub> | <a href="docs/screenshots/ru/dark/log.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/ru/dark/log.png"><img src="docs/screenshots/ru/light/log.png" width="200" alt="Журнал подключений"></picture></a><br><sub><a href="docs/screenshots/ru/light/log.png">Светлая</a> · <a href="docs/screenshots/ru/dark/log.png">Тёмная</a></sub> |

</details>

_На скриншотах показаны демонстрационные данные._

## Возможности

### Подключение к WARP

- При создании туннеля выберите MASQUE или AmneziaWG. Для MASQUE доступны HTTP/2 и HTTP/3. Если отключить обфускацию в профиле AmneziaWG, в списке появится WireGuard.
- Поиск доступной точки подключения в пяти режимах от turbo до ironclad. Если адрес уже известен, укажите IP и порт вручную.
- DNS можно выбрать из списка или указать вручную. Поддерживаются IP-адреса и DNS over HTTPS.
- Поле SNI перенесли в настройки сети. Раздел «Дополнительно» убрали. Обычные настройки туннеля можно снимать на скриншотах.

### Рукопожатие и подписки

- Для рукопожатия MASQUE HTTP/3 через IPv4 можно выбрать Psiphon с кодом страны, SOCKS5, HTTP-прокси или сервер из подписки. После рукопожатия трафик идёт через WARP.
- Подписки и Psiphon теперь на одной вкладке. Для рукопожатия нажмите «Выбрать сервер», выберите провайдера и сервер. При прямом подключении строка рукопожатия не показывается.
- Встроенный Xray поддерживает ссылки VLESS, VMess, Trojan, Shadowsocks и Hysteria 2. Можно добавить один сервер или подписку, найти сервер по имени и проверить задержку для одного сервера или всего списка.
- Автообновление подписок и передача HWID провайдеру. Если публичный список на GitHub недоступен, Warped пробует зеркала. Всего до пяти попыток, включая исходный адрес.

### Обфускация и маршрутизация

- Для AmneziaWG доступны готовые шаблоны и ручная настройка Jc, Jmin, Jmax и I1–I5. Свои настройки можно сохранить как шаблон.
- Входной туннель в профиле остаётся активным до отключения. Входной туннель в настройках подписки отключается после рукопожатия.
- Раздельное туннелирование в трёх режимах. Через WARP можно направить все приложения, только выбранные или все, кроме выбранных.
- При обрыве туннеля можно блокировать трафик приложений, которые используют VPN. На Wi-Fi Warped автоматически пробует восстановить соединение.
- В списке туннелей видны сервер для рукопожатия, IP-адрес, флаг страны и объём переданных данных.
- В настройках появился журнал последних 100 событий подключения. Его можно скопировать и очистить. В журнал не попадают ключи, IP-адреса и ссылки подписок.

## Установка

Скачайте APK из [последнего релиза](https://github.com/openwarpkit/warped/releases/latest). Если не знаете архитектуру устройства, выберите `universal`.

| Файл · [v0.2](https://github.com/openwarpkit/warped/releases/tag/v0.2) | Для каких устройств |
| --- | --- |
| [`universal`](https://github.com/openwarpkit/warped/releases/download/v0.2/warped_0.2_universal.apk) | Все поддерживаемые устройства |
| [`arm64-v8a`](https://github.com/openwarpkit/warped/releases/download/v0.2/warped_0.2_arm64-v8a.apk) | Большинство современных телефонов и планшетов |
| [`armeabi-v7a`](https://github.com/openwarpkit/warped/releases/download/v0.2/warped_0.2_armeabi-v7a.apk) | Устройства с 32-битным процессором ARM |
| [`x86_64`](https://github.com/openwarpkit/warped/releases/download/v0.2/warped_0.2_x86_64.apk) | Устройства и эмуляторы на x86_64 |

[SHA256SUMS](https://github.com/openwarpkit/warped/releases/download/v0.2/SHA256SUMS) · [THIRD_PARTY_NOTICES.md](https://github.com/openwarpkit/warped/releases/download/v0.2/THIRD_PARTY_NOTICES.md)

- Минимальная версия · Android 10 (API 29)
- Целевая версия · Android 17 (API 37)

## Первое подключение

1. Откройте «Туннели», нажмите «+» и выберите MASQUE или AmneziaWG.
2. Задайте имя туннеля и сохраните его.
3. Включите туннель и подтвердите системный запрос на VPN.

| Добавить туннель |
| :---: |
| <a href="docs/screenshots/ru/dark/type.png"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/ru/dark/type.png"><img src="docs/screenshots/ru/light/type.png" width="310" alt="Добавить туннель"></picture></a><br><sub><a href="docs/screenshots/ru/light/type.png">Светлая</a> · <a href="docs/screenshots/ru/dark/type.png">Тёмная</a></sub> |

## Разрешения и приватность

Android запрашивает разрешение на создание VPN. Профили и подписки хранятся на устройстве в зашифрованном виде. Для отображения IP-адреса и флага Warped обращается к Cloudflare через туннель.

При загрузке подписки Warped передаёт провайдеру идентификатор устройства (HWID), название ОС и модель устройства. Публичным спискам GitHub и их зеркалам эти данные не передаются.

## Сборка из исходного кода

Клонируйте `warped` и `warped-core` в одну папку. Установите JDK 21, Python 3.11 или новее, Android SDK 37.1 и NDK 28.2.13676358. Для первой сборки нужен интернет.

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

Без `warped-core` отладочная сборка использует готовый Aether. Для ручной настройки обфускации WireGuard нужен `warped-core`.

## Проекты и лицензии

[WG Tunnel](https://github.com/wgtunnel/android) · [Aether](https://github.com/CluvexStudio/Aether) · [warped-core](https://github.com/openwarpkit/warped-core) · [libXray](https://github.com/XTLS/libXray) · [Xray-core](https://github.com/XTLS/Xray-core)

[Лицензия](LICENSE) · [Сторонние компоненты](THIRD_PARTY_NOTICES.md)
