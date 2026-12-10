# HA Android Widget

Standalone Android application (`cl.hauslink.hawidget`) providing a Braun-inspired Jetpack Glance home-screen widget for Home Assistant, a fullscreen WebView launcher for the HA Tablet Dashboard, a native 2×2 EZVIZ camera viewer with PTZ controls, WebSocket realtime updates while unlocked, and GitHub Releases OTA updates.

## Tech Stack

- **Package / Application ID**: `cl.hauslink.hawidget`
- **SDK**: `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`
- **Build Toolchain**: Gradle Wrapper `9.6.0`, Android Gradle Plugin `9.1.0`, Kotlin Compose Plugin `2.3.21`, Java `17` target
- **Libraries**:
  - Jetpack Compose BOM `2025.05.00` + Material 3
  - Jetpack Glance `1.1.1` (`glance-appwidget`, `glance-material3`)
  - WorkManager `2.10.1`, DataStore Preferences `1.1.7`
  - OkHttp `4.12.0`, Kotlinx Serialization JSON `1.8.1`

## Architecture & Directory Layout

```text
app/src/main/java/cl/hauslink/hawidget/
├── HaWidgetApplication.kt        # Registers ScreenStateReceiver on app process start
├── data/
│   ├── HaApiClient.kt            # REST client with local -> external fallback & ping check
│   ├── HaEntitiesConfig.kt       # Tracked HA entities, clean light labels, Midea & camera config
│   ├── SettingsStore.kt          # DataStore preferences + legacy default URL migration
│   ├── UpdateManager.kt          # GitHub Releases OTA checker, APK downloader, FileProvider installer
│   └── WidgetStateStore.kt       # Persisted widget entity snapshot & selected climate zone
├── realtime/
│   ├── HaRealtimeService.kt      # ForegroundService (dataSync) using OkHttp /api/websocket
│   └── ScreenStateReceiver.kt    # BroadcastReceivers for USER_PRESENT / SCREEN_OFF & BootCompletedReceiver
├── ui/
│   ├── MainActivity.kt           # Fullscreen Dashboard WebView + OTA banner + settings FAB
│   ├── SettingsActivity.kt       # Compose settings, HA test, WebSocket/battery & OTA section
│   └── CamerasActivity.kt        # Native 2x2 camera snapshot grid + HD/SD stream + PTZ pad
├── widget/
│   ├── HaDashboardWidget.kt      # Braun Glance widget (lights + 5 ambient temps + Portón)
│   ├── HaDashboardWidgetReceiver.kt
│   └── HaWidgetActions.kt        # Glance ActionCallbacks (lights, gate, climate, refresh)
└── worker/
    └── HaSyncWorker.kt           # Periodic 15m + on-demand REST fallback sync
```

## Widget Layout

1. **Top Status Bar**: Connection status dot (`Local` / `Externa` / `Sin conexión`), last sync timestamp (`HH:mm`), `Cámaras` button (opens `CamerasActivity`), and manual `Refrescar` button.
2. **Row 1**:
   - **Weather (`weather.casa`)**: Vector weather icon, temperature (°C), Spanish condition label, humidity & wind speed.
   - **Monitor DIN**: Watts (`W`), Amperes (`A`, `mA` auto-converted), Volts (`V`), and status badge (`Normal`, `Alto`, `Sobrecarga`, `Alerta`, `Offline`).
3. **Row 2 (`CLIMA · MIDEA`)**: Master (`Todos`) + 5 zones (`Kito`, `Living`, `Matrim`, `Ángeles`, `Pasillo`), target & ambient temps, `−`/`+` step buttons, mode toggles (`Frío`, `Calor`, `Auto`, `ON`/`OFF`), and fan speed row when widget height permits.
4. **Row 3 (`CONTROL HOGAR`)**: Active lights counter + `Apagar` button, vertical 50/50 split with 4 stacked light buttons on the left (`luces estacionamiento`, `frontis`, `focos`, `colgante`) and 5 stacked ambient temperature sensors in a single column on the right (`Cocina`, `Matrim`, `Ángeles`, `Kito`, `Exterior`), plus full-width `Portón` control button below.

## Tracked Home Assistant Entities

- **Weather**: `weather.casa` (auto-fallback to first `weather.*`)
- **Monitor DIN**:
  - `sensor.pasillo_disyuntor_inteligente_tipo_riel_potencia_disyuntor`
  - `sensor.pasillo_disyuntor_inteligente_tipo_riel_voltaje_disyuntor`
  - `sensor.pasillo_disyuntor_inteligente_tipo_riel_corriente_disyuntor`
  - `input_number.umbral_exceso_amperes` (default `34.0` A)
- **Midea Climate (non-ANWO)**: `climate.150633096362223_climate` (Kito), `climate.150633096351422_climate` (Living), `climate.150633096351388_climate` (Matrim), `climate.150633096351406_climate` (Ángeles), `climate.151732607976063_climate` (Pasillo)
- **Lights**: `switch.luces_estacionamiento_luces_estacionamiento`, `switch.luces_frontis_y_living_luz_frontis_1`, `switch.luces_frontis_y_living_luz_frontis_2`, `switch.luces_frontis_y_living_luz_living`
- **Ambient Temperature Sensors (5)**: `sensor.cocina_tdeg_cocina_temperatura` (`Cocina`), `sensor.tdeg_dormitorio_matrimonial_temperatura` (`Matrim`), `sensor.dormitorio_angeles_tdeg_pieza_angeles_temperatura` (`Ángeles`), `sensor.dormitorio_kito_tdeg_pieza_kito_temperatura` (`Kito`), `sensor.exterior_tdeg_exterior_temperatura` (`Exterior`), with dynamic discovery fallback for `device_class = temperature` (excluding battery/diagnostic sensors).
- **Gate**: `binary_sensor.porton_parcela_estado_porton_parcela`, `switch.porton_parcela_porton_parcela`
- **Cameras**: `camera.cocina_camara_cocina`, `camera.pasillo_camara_pasillo`, `camera.exterior_atras_y_estacionamiento`, `camera.exterior_estacionamiento_ch2`

## Default URLs & Migration

- **HA Local URL**: `http://192.168.3.245`
- **HA External URL**: `https://ha.hauslink.cl`
- **Dashboard Local URL**: `http://192.168.3.245/local/tablet/index.html` (auto-migrated if previously saved as `http://192.168.3.245`)
- **Dashboard External URL**: `https://ha.hauslink.cl/local/tablet/index.html`
- Saved Long-Lived Access Token (`ha_token`) is never overwritten during defaults migration.

## Realtime WebSocket & Background Sync

- `ScreenStateReceiver` listens for `ACTION_USER_PRESENT` / `ACTION_SCREEN_ON` (starts `HaRealtimeService` and triggers an immediate `get_states` + HA ping) and `ACTION_SCREEN_OFF` (closes WebSocket and stops the service).
- `HaRealtimeService` connects to `/api/websocket` (`ws://` local with fallback to `wss://` external), authenticates with a handshake timeout, fetches initial state (`get_states` debounced), subscribes to `state_changed` filtered via `HaEntitiesConfig.isRealtimeTrackedEntity(...)`, coalesces bursts (`350ms` / `1s` min interval) before updating Glance, runs a ping/pong + staleness watchdog (`12s` silence ping, `4s` pong timeout, `15s` fallback `get_states`), reacts to network changes (`ConnectivityManager.NetworkCallback`), and reconnects with `2s`/`5s`/`10s` backoff while unlocked.
- `SettingsActivity` exposes live WebSocket status diagnostics (`HaRealtimeService.statusFlow`), a 1-tap `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` prompt (required on Android 12–15 so background FGS start on screen unlock is not blocked), and manual reconnection.
- `HaSyncWorker` (15-minute periodic WorkManager job) and the widget `Refrescar` button provide fallback synchronization.

## Local Build (Windows)

System `java` may point to an older JRE; point `JAVA_HOME` to Android Studio's JBR before running Gradle:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat assembleDebug
.\gradlew.bat assembleRelease
```

Default versioning in `app/build.gradle.kts` (`versionCode = 11`, `versionName = "0.3.1"`) can be overridden via `-PversionCode` and `-PversionName`.

## CI/CD & OTA Updates (GitHub Releases)

- Workflow: `.github/workflows/release-apk.yml` triggers on every `push` to `dev`.
- CI builds a signed release APK with `versionCode = 10 + github.run_number` and `versionName = 0.3.${github.run_number}`, then publishes GitHub Release `v0.3.${github.run_number}` marked `latest`.
- `UpdateManager` checks `https://api.github.com/repos/hauslinkpropiedades/ha-android-widget/releases/latest`, maps `v0.3.<N>` to `10 + N`, downloads the `.apk` asset to `cacheDir/updates/`, and launches `Intent.ACTION_VIEW` via `FileProvider` (`${applicationId}.fileprovider`).

### Required GitHub Secrets

- `KEYSTORE_BASE64`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

### Local Non-Tracked Files

- `keystore/release.jks` (gitignored; must match the GitHub Secrets keystore)
- `local.properties` (`sdk.dir=...`)
- `.git/hooks/post-commit` (auto-pushes `dev` to `origin` after each commit)

## Home Assistant Reverse Proxy Requirement

For `https://ha.hauslink.cl` via Cloudflare Tunnel, ensure Home Assistant `configuration.yaml` trusts the tunnel proxy subnet:

```yaml
http:
  use_x_forwarded_for: true
  trusted_proxies:
    - 172.30.33.0/24
```
