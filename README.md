<div align="center">

[![Core](https://img.shields.io/badge/Core-taran--server-blue?logo=github&logoColor=white)](https://github.com/buldozerchik/taran-server)
![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white)
![Material 3](https://img.shields.io/badge/Material-3-757575?logo=materialdesign&logoColor=white)
![License](https://img.shields.io/badge/license-GPL--3.0-blue)
</div>

![taran для Android: подключение, серверы, раздельное туннелирование и настройка](banner.png)

> **Disclaimer.** Проект предназначен **исключительно для образовательных и исследовательских целей.**

> [!WARNING]
> **Переход на версию 5 требует настройки приложения с нуля.** Перед обновлением сохраните данные доступа к своему VPS и параметры подключения. После обновления заново добавьте сервер или импортируйте новую ссылку на вкладке "Соединение" (+), затем проверьте параметры VPN и раздельного туннелирования. При первом запуске v5 после обновления приложение покажет однократное предупреждение.

## Возможности

- **Добавление нескольких серверов**
- **Клонирование конфигурации серверов**
- **Быстрая установка на VPS**
- **Возможность делиться конфигами**
- **Встроенный VPN** (WireGuard / AmneziaWG) без отдельного VPN-клиента
- **Локальный прокси** для внешнего клиента
- **Relay / Direct** - подключение через TURN или напрямую
- **[Каскад](docs/cascade.md)** — выбор промежуточного VPS для Direct и Relay, настройка и удаление маршрута по SSH
- **Импорт подключения** по ссылке или QR-коду
- **Бэкапы**
- **Раздельное туннелирование**
- **Вход в VK** через WebView или импорт cookies, с проверкой и обновлением сессии
- **VK WorkSpace**: гостевое подключение по ссылке без аккаунта VK
- **[Custom](docs/custom.md)**: экспериментальное получение TURN-доступа через страницу конференции с проверкой канала до своего сервера
- **Скорость в уведомлении** по желанию пользователя, сезонное оформление

## Требования

- **Android 7.0+** (API 24)
- **Архитектура процессора:** `arm64-v8a` или `armeabi-v7a`
- **VPS**
- **Ссылка на звонок** для режима Relay; для Direct не требуется

## Локальная сборка обновлённого ядра

Авторизация VK и гостевой WorkSpace требуют нового AAR с методами VK-сессии и событиями авторизации. Для проверки до публикации нового релиза ядра поместите свежие `taran.aar` и `install.sh` из соседнего `taran-server` в `app/libs/` и собирайте с `-PtaranAar=local`:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug -PtaranAar=local --no-configuration-cache
```

В `gradle.properties` подготовлен пин `taranAar=5.0.0` — версия Taran, включающая изменения upstream 5.1.0. Сначала опубликуйте серверный релиз с `taran.aar`, `install.sh` и `checksums.txt`; до этого используйте локальный режим. AAR 4.x несовместим с новой авторизацией. Версию приложения обновит Release Please после слияния.

Профили и явно заданные порты сохраняются. Для VK Calls после обновления войдите в VK на экране аккаунта; гостевые ссылки WorkSpace и режим Direct не требуют VK-сессии. Cookies не включаются в ссылки подключения и резервные копии. Порт нового сервера по умолчанию — `53530/UDP`.

## Благодарности

- **[@hackdiaz-dev](https://github.com/hackdiaz-dev)** — за развитие [FreeTurn Android](https://github.com/hackdiaz-dev/turn-proxy-android), на основе которого развивается Taran Android.
- **[@Moroka8](https://github.com/Moroka8)** - форк ядра [vk-turn-proxy](https://github.com/Moroka8/vk-turn-proxy)
- **[@alexmac6574](https://github.com/alexmac6574)** - форк ядра [vk-turn-proxy](https://github.com/alexmac6574/vk-turn-proxy)
- **[@cacggghp](https://github.com/cacggghp)** - оригинальное [vk-turn-proxy](https://github.com/cacggghp/vk-turn-proxy)
- **[@MYSOREZ](https://github.com/MYSOREZ)** - оригинальный Android-клиент [vk-turn-proxy-android](https://github.com/MYSOREZ/vk-turn-proxy-android)
- **[@1984Enjoyer](https://github.com/1984Enjoyer)** - огромный вклад в проект
