# CueSync — Память проекта (ТЗ, архитектура и карта файлов)

## 1. Исходное ТЗ и жёсткие ограничения
- **Назначение:** публичное open-source Android-приложение-конструктор развлекательных сценариев, Bluetooth-пульта и синхронизированных групповых действий с максимальным легальным контролем подключённых устройств.
- **Строго БЕЗ Root** и **БЕЗ Google Play Services** (без Firebase / Nearby Connections; совместимость с Android 8–17: HyperOS, OneUI, MagicOS, Huawei без GMS, Pixel/AOSP, кастомные ROM).
- **Сборка только в облаке (GitHub Actions):**
  1. Подписанный release APK (`minSdk = 26`, `targetSdk = 35`).
  2. Статический бинарник Go-релея (`CGO_ENABLED=0`, `linux/amd64` и `linux/arm64`).
- **Инфраструктура VPS (AlmaLinux):**
  - ~206 МБ свободной ОЗУ, ~1.5 ГБ свободного диска; на порту `443` работает Amnezia Xray.
  - Порт релея настраиваемый (ориентир `8443`), домен друга `app.ficha.website` (**без Cloudflare**, прямой DNS + TLS), плюс настраиваемое поле `Relay URL` в приложении.
  - Go-релей без Docker и БД: комнаты только в RAM, `systemd` `MemoryMax=50M`, лимит медиафайла `<= 1.5 МБ`, потолок дискового кэша `150 МБ`, TTL `5 минут` (или удаление при закрытии комнаты), стриминг файлов без загрузки в RAM, rate-limit по IP, без логирования каждого пакета на диск.
- **Экономия ОЗУ на телефоне:** 0 МБ фоновых сервисов в простое. Сервисы работают только при активных действиях, включённом мониторинге триггеров, BT-сессии или подключённой комнате.
- **Прозрачность и безопасность:** 0 аналитики, 0 трекеров, 0 скрытых запросов. Всегда есть кнопка экстренной остановки **«СТОП ВСЁ»** (и точечная остановка конкретных задач/таймеров). В репозитории будет `PRIVACY_AND_SECURITY.md`.
- **Дизайн и локализация:** тёмный неоновый интерфейс на Jetpack Compose (без пастельного Material You). Языки: English (основной) + Русский, выбор при первом запуске и смена в Настройках с сохранением всех данных.

### Функциональные модули
- **Действия (во всех 3 режимах):** громкость `0–100%` (`MUSIC`, `ALARM`, `RING`, `NOTIFICATION`) с автовозвратом и обработкой DND; встроенные звуки (0 байт трафика) и свои MP3/OGG с циклом и fade-in; TTS (скорость, тон); полноэкранный оверлей (текст, картинка, GIF, экраны-розыгрыши) с временной яркостью и `WakeLock`; фонарик (постоянный, стробоскоп, SOS); вибрация (пресеты и паттерны); фейк-уведомления; обратная телеметрия (батарея, громкость, экран, медиа, задержка).
- **Режим А (Локальный конструктор):** JSON-хранилище, экспорт/импорт `.json`/`.zip` с медиа; триггеры: ручной, точный таймер/время (`AlarmManager.setAlarmClock` + `WakeLock`), входящее уведомление (`NotificationListenerService` с фильтром пакета/слова и cooldown), разблокировка (`USER_PRESENT`), зарядка, встряхивание; последовательные и параллельные цепочки.
- **Режим Б (Bluetooth-пульт):** Bluetooth Classic RFCOMM с фиксированным UUID, бинарный фрейминг `[4 байта длина JSON][JSON][файл]`, heartbeat; роли Приёмник / Пульт, Live-панель (включая ползунки громкости) и отложенный запуск (Armed BT через `AlarmManager`).
- **Режим В (Интернет-комнаты):** 6-значный код + QR, распределение сценариев Хостом, явное согласие (Consent) и предпросмотр у участника, NTP-синхронизация часов (`clockOffsetMs`), Armed Sync (предзагрузка медиа + `AlarmManager`) и Live Director.

---

## 2. Зафиксированные решения
- **Название:** `CueSync`
- **Пакет (`applicationId`):** `org.cuesync.app` (не привязан к домену друга ради совместимости обновлений).
- **Подпись APK:** постоянный release-ключ в GitHub Secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), автоматический рост `versionCode` от `GITHUB_RUN_NUMBER`.
- **Остановка:** поддерживается как глобальный Kill-Switch («СТОП ВСЁ» в приложении и шторке), так и точечная остановка отдельного запущенного сценария (`runId`) или снятие одного таймера.
- **Сеть релея:** прямой DNS на `app.ficha.website` (без Cloudflare Proxy) + поддержка произвольного `ws://`/`wss://` URL в настройках.

---

## 3. Прогресс по этапам
- [x] **Этап 0:** нейминг, структура монорепозитория, стратегия сети и ключей подписи.
- [x] **Этап 1:** Gradle, GitHub Actions, тёмный неоновый UI, выбор языка EN/RU, Мастер разрешений с OEM-подсказками, локальный логгер крашей, Настройки.
- [x] **Этап 2:** движок действий (VolumeGuard, HardwareEffects, OverlayManager, ActionExecutor, ExecutionForegroundService с Kill-Switch, ScenarioAlarmScheduler) и экран Локального конструктора.
- [ ] **Этап 3:** локальные триггеры (уведомления, зарядка, разблокировка, встряхивание) + экспорт/импорт `.json`/`.zip` *(в процессе)*.
- [ ] **Этап 4:** Bluetooth-пульт (RFCOMM протокол, медиа чанками, Live и Armed BT).
- [ ] **Этап 5:** Go WebSocket-релей (`/server`), `systemd` (`MemoryMax=50M`), деплой на VPS.
- [ ] **Этап 6:** модуль Интернет-комнат в Android-приложении (QR, Consent, NTP, Armed Sync, Live Director).
- [ ] **Этап 7:** `PRIVACY_AND_SECURITY.md`, финальная полировка, релиз `v1.0.0`.

---

## 4. Карта файлов репозитория

### Корень и CI
- `settings.gradle.kts` — репозитории зависимостей и подключение модуля `:app`.
- `build.gradle.kts` — версии плагинов AGP `8.7.3`, Kotlin `2.0.21`, Compose и Serialization.
- `gradle.properties` — параметры JVM/Gradle и Kotlin.
- `.github/workflows/build.yml` — облачная сборка подписанного `CueSync-release.apk` (JDK 17, Gradle 8.11.1) и статических Go-бинарников (`amd64`/`arm64`).
- `docs/PROJECT_MEMORY.md` — этот документ.

### Android-модуль (`app/`)
- `app/build.gradle.kts` — конфигурация `org.cuesync.app` (`minSdk=26`, `targetSdk=35`), авто-`versionCode`, подпись из Secrets, R8/minify, зависимости Compose + Serialization + Coroutines (0 GMS).
- `app/proguard-rules.pro` — `-dontobfuscate` для читаемых краш-логов и аудита + правила `kotlinx.serialization`.
- `app/src/main/AndroidManifest.xml` — все разрешения Android 8–17, `MainActivity`, `ExecutionForegroundService`, `ScenarioAlarmReceiver`, `CueNotificationListenerService`, `TriggerMonitorService`.
- `app/src/main/res/xml/network_security_config.xml` — системные сертификаты TLS + опциональный `cleartext` для временного теста по IP.
- `app/src/main/res/drawable/ic_app_icon.xml` — векторная тёмно-неоновая иконка.
- `app/src/main/res/values/themes.xml` — тёмная тема без белой вспышки.
- `app/src/main/res/values/strings.xml` и `values-ru/strings.xml` — локализация EN/RU.

### Ядро (`org.cuesync.app.core`)
- `CueSyncApp.kt` — `Application.onCreate()`: инициализирует только `AppLogger`, `AppPrefs`, `ScenarioRepository` (0 фоновых сервисов).
- `MainActivity.kt` — точка входа UI, `attachBaseContext` с сохранённым языком, Edge-to-Edge, нижняя навигация и глобальная полоса «СТОП ВСЁ».
- `core/AppPrefs.kt` — локальное сохранение языка (`en`/`ru`), флага первого запуска и `Relay URL` в `SharedPreferences`.
- `core/AppLogger.kt` — локальные логи и перехватчик крашей (`filesDir/logs/`), автообрезка ~150 КБ, экспорт отчёта в один тап.
- `core/PermissionHelper.kt` — проверка всех разрешений Android 8–17, определение OEM-бренда и безопасный запуск системных настроек.

### Движок сценариев (`org.cuesync.app.engine`)
- `engine/ScenarioModels.kt` — все `@Serializable` модели (`CueScenario`, `CueAction`, `ScenarioTrigger`, перечисления типов действий и триггеров).
- `engine/ScenarioRepository.kt` — сохранение сценариев в `filesDir/scenarios.json` и импорт медиа в `filesDir/media/` с жёстким лимитом `1.5 МБ`.
- `engine/VolumeGuard.kt` — точное выставление громкости `0–100%` по каналам, автовозврат исходного уровня, перехват `SecurityException` при DND.
- `engine/HardwareEffects.kt` — фонарик (steady/strobe/SOS), вибрация, 5 встроенных синтезированных звуков (`AudioTrack`), свои MP3/OGG (`MediaPlayer` + fade-in/loop), ленивый TTS.
- `engine/OverlayManager.kt` — полноэкранный `WindowManager` оверлей поверх приложений и блокировки: текст, картинки, анимированные GIF, розыгрыши, временная яркость, `WakeLock`, закрытие двойным тапом / `✕`.
- `engine/ActionExecutor.kt` — оркестратор (последовательный/параллельный режим), реестр `activeRuns`, точечная остановка (`stopRun`/`stopScenario`) и глобальный Kill-Switch (`stopAll`), локальные фейк-уведомления.
- `engine/ExecutionForegroundService.kt` — FGS (`mediaPlayback|specialUse`, `START_NOT_STICKY`) с постоянной кнопкой «СТОП ВСЁ» в шторке.
- `engine/ScenarioAlarmScheduler.kt` — точные будильники `AlarmManager.setAlarmClock` + `ScenarioAlarmReceiver` (пробуждение из Doze с `PARTIAL_WAKE_LOCK` + обработка Kill-Switch).
- `engine/PresetBackupManager.kt` — экспорт и импорт сценариев в `.json` и `.zip` (включая медиафайлы, с защитой от zip-slip и проверкой лимита 1.5 МБ).

### Триггеры (`org.cuesync.app.triggers`)
- `triggers/CueNotificationListenerService.kt` — триггер входящих уведомлений (фильтр по пакету и ключевому слову, игнорирование собственных и ongoing-уведомлений, cooldown).
- `triggers/TriggerMonitorService.kt` — запускаемый вручную FGS (`specialUse`, 0 МБ в простое) для триггеров разблокировки (`USER_PRESENT`), зарядки (`ACTION_POWER_CONNECTED`) и двойного встряхивания (`TYPE_ACCELEROMETER`).

### Интерфейс (`org.cuesync.app.ui`)
- `ui/theme/CueSyncTheme.kt` — палитра `CueColors`, `NeonCard`, `StatusPill`.
- `ui/screens/LanguageSelectionScreen.kt` — экран выбора языка при первом запуске.
- `ui/screens/HubScreen.kt` — главный экран со статусом простоя, прогрессом прав и сводкой устройства.
- `ui/screens/LocalScenariosScreen.kt` — конструктор сценариев, быстрая тестовая панель, управление активными задачами/таймерами, триггерами и экспортом/импортом.
- `ui/screens/PermissionWizardScreen.kt` — Мастер разрешений + инструкция по «Ограниченным настройкам» и OEM-подсказки.
- `ui/screens/LogsScreen.kt` — просмотрщик логов и крашей.
- `ui/screens/SettingsScreen.kt` — переключение языка, настройка `Relay URL`, версия сборки.
