# Publicación en Google Play

Este repo contiene solo la app Android. Antes de subirla a Play Console:

## Decisiones bloqueantes

- **applicationId**: hoy es `ar.wss.castea`. El ID elegido para el primer upload
  queda fijo para siempre; si no controlás ese dominio/namespace, crear una
  cuenta de desarrollador y un ID propio antes de publicar.
- **Keystore**: `keystore/lanzar-release.jks` y `keystore.properties` conservan el
  nombre/alias heredados por compatibilidad con la clave ya creada; están
  ignorados por git. Hacé backup del `.jks`; sin él no se pueden publicar
  actualizaciones.
- **Firma**: para Play usar Play App Signing y subir un **Android App Bundle**
  (`.aab`), no un APK.

## Build

```bash
./gradlew testDebugUnitTest
./gradlew bundleRelease
```

Salida: `app/build/outputs/bundle/release/app-release.aab`.

## Ficha de Play Store

- Nombre: Castea
- Idiomas: español (default), inglés, portugués, italiano y francés.
- Categoría sugerida: Video Players & Editors.
- Icono 512×512 y feature graphic 1024×500: exportar desde el icono adaptativo
  nuevo (`ic_launcher_foreground` + `ic_launcher_background`). El vector actual
  está en `app/src/main/res/drawable/`.
- Capturas: reemplazar las de `docs/` por capturas nuevas con el logo y la UI
  localizada.
- Privacidad: la app no tiene cuenta ni backend propio para el usuario final;
  resuelve links directos/páginas y guarda progreso, tokens de TV y recientes
  solo en el teléfono. Hace falta una URL pública de política de privacidad
  aunque el procesamiento sea local.

## Data safety / permisos

Declarar en Play Console:

- Internet: resolver links, metadata, HLS y descargar video para el teléfono.
- Red local/Wi-Fi: SSDP, DLNA, Samsung Tizen WebSocket, LG webOS y proxy HTTP
  local para la TV.
- Wake lock y foreground service de media playback: el teléfono sirve el video
  mientras la TV reproduce y la pantalla está apagada.
- Notificaciones: mostrar la notificación del proxy y permitir detenerlo.
- Tráfico HTTP local: `usesCleartextTraffic=true` es necesario para DLNA y para
  el proxy local; explicar el motivo si Play lo solicita.
- No se recopilan datos con cuentas, anuncios ni analytics.

## Checklist antes de subir

- [ ] Confirmar applicationId/signing.
- [ ] Generar AAB y subirlo a Internal testing.
- [ ] Probar instalación desde Play en un teléfono limpio.
- [ ] Probar Chromecast, DLNA y Samsung/LG.
- [ ] Revisar las 5 traducciones en el dispositivo.
- [ ] Tener política de privacidad pública.
- [ ] Reemplazar capturas viejas.
- [ ] Completar content rating y data safety.
