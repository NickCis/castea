# Castea — app Android

App genérica para **compartir un link y verlo en la TV**. Acepta links directos
(HLS, DASH, MP4, TS, WebM, MKV…) y páginas que expongan el video con metadata
estándar (JSON-LD, Open Graph, `<link>` o `<source>`).

- Reproductor Media3/ExoPlayer con HLS, subtítulos VTT y reanudación local.
- Chromecast con el receptor por defecto de Google Cast.
- DLNA/UPnP (`SetAVTransportURI`) para Samsung, LG y otros renderers.
- Samsung Tizen por WebSocket: abre el navegador de la TV.
- LG webOS por SSAP: intenta el reproductor nativo y cae al navegador.
- Descubrimiento SSDP + alta manual por IP.
- Guarda progreso, tokens de TV y links recientes solo en el teléfono.
- Localización: español (default), inglés, portugués, italiano y francés.
- Publicación: ver [`docs/PUBLISHING.md`](docs/PUBLISHING.md).

## Capturas

Las capturas de `docs/` se retiraron antes de publicar el repo porque mostraban
la marca vieja y un sitio real. Hay que regenerarlas con la UI y la marca
actuales para el README y la ficha de Play Store.


## Estado

| Área | Estado |
| --- | --- |
| Compilación debug/release + firma | ✅ |
| Tests unitarios (64) | ✅ |
| UI en emulador Android | ✅ home, reproductor, navegador, hoja de TVs, ayuda y errores |
| Navegador integrado + detección de media | ⚠️ implementado, pendiente de prueba en hardware |
| Reproducción HLS en el teléfono | ✅ emulador con un HLS local (240p) |
| Resolución de metadata/JSON | ✅ emulador con HTML/JSON local |
| Reproducción de un HLS en vivo | ✅ validada con un sitio real |
| Chromecast | ⚠️ implementado, falta probar con hardware |
| DLNA + proxy TS local | ✅ validado en la QLED con el APK |
| Samsung Tizen WS | ⚠️ implementado; la QLED usa DLNA/TS, no hizo falta |
| LG webOS SSAP | ⚠️ implementado, falta emparejar con la TV |
| Duplicación de pantalla | Documentada; la activa el usuario desde Android |

> El emulador de este entorno corre sin KVM (TCG), así que Android es muy lento
> y la inyección de toques es intermitente. Se validó lo importante (render,
> share intent, resolución JSON, HLS, MediaCodec y navegación). La QLED real
> reprodujo el TS servido por el teléfono con el APK.

### Validación realizada

- Build debug y release firmado (`apksigner verify`).
- `./gradlew testDebugUnitTest`: 64 tests.
- Share intent `ACTION_SEND` abre el reproductor.
- HLS local de 4 segmentos servido por HTTP y reproducido con ExoPlayer y
  MediaCodec (video visible, seekbar y controles).
- Backend JSON local con título, sinopsis y subtítulo VTT; la app muestra los
  metadatos y agrega la pista.
- **HLS en vivo**: compartir una página con metadata estándar resolvió el HLS y
  lo reprodujo con ExoPlayer/MediaCodec, título, sinopsis y subtítulos.
- **QLED real**: `GetProtocolInfo` devolvió 292 entradas sin `mpegurl`; HLS no,
  MP4 sí, MPEG-TS sí.
- **TS remux real**: el kit local sirvió un TS de 5 segmentos y luego un TS
  chunked de 10 segmentos; la TV quedó en `PLAYING` (posición 17s y 8s).
- **Proxy TS en la app**: test unitario JVM que sirve un TS chunked a partir de
  un master/variante/segmentos y también expone el HLS reescrito.
- **Navegador**: detección de requests `.m3u8`/`.mpd`/`.mp4`/`.ts` con aviso
  para enviar a la TV, sin bloquear la página.
- **Descubrimiento estándar**: JSON-LD `VideoObject`, `og:video:type`,
  `<link rel=alternate>` y `<source>`; 12 tests nuevos.
- **APK en la QLED**: reproducción confirmada por el usuario con el TS local.
  Resultados completos en [`../docs/TV_TEST_RESULTS.md`](../docs/TV_TEST_RESULTS.md).
- Los pósters que apuntan a un sprite BIF u otro no-imagen se descartan para no dejar un recuadro vacío.
- Pantalla de error de red, hoja de TVs (Chromecast no disponible + DLNA vacío)
  y hoja de ayuda.

> Para darle internet al emulador se usó un proxy HTTP CONNECT en el host y
> `adb reverse`; el emulador no tiene salida directa en este entorno.

## Requisitos

- Android 8.0 (API 26) o superior.
- Misma red Wi-Fi que la TV para DLNA/Samsung/LG.
- Google Play Services solo para Chromecast. Sin Play Services, DLNA/Samsung/LG
  siguen funcionando.

## Compilar

Necesitás JDK 17 o 21 y el Android SDK con `platforms;android-35` y
`build-tools;35.0.0`.

```bash
cd android

# Ruta del SDK (una sola vez, no se versiona)
echo 'sdk.dir=/ruta/a/Android/Sdk' > local.properties

JAVA_HOME=/ruta/al/jdk ./gradlew :app:assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Para release:

```bash
JAVA_HOME=/ruta/al/jdk ./gradlew :app:assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

El release usa `keystore.properties` si existe. Si no existe, firma con la clave
debug (sirve para sideload, no para publicar).

## Instalar

Con ADB:

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

O copiá el APK al teléfono y abrilo (hay que permitir “instalar apps
desconocidas” para el explorador o el chat desde el que lo abras).

La app no está en Play Store; es sideload.

## Usar

1. Abrí un video en el navegador.
2. Menú → **Compartir** → **Castea**.
3. La app determina qué es el link y consigue el video.
4. Tocá **Enviar a TV** y elegí el dispositivo.

También podés pegar en la pantalla principal:

- un link directo: `.m3u8`, `.mpd`, `.mp4`, `.ts`, `.webm`, `.mkv`, `.mov`.
- una página que tenga JSON-LD `VideoObject`, `og:video`/`og:video:type`,
  `<link rel="alternate">`, `<video>/<source>` o una URL de media en el HTML.
- un link `castea://play?url=...` (abrir el reproductor) o
  `castea://browse?url=...` (abrir el navegador integrado).

No hay IDs, hosts ni backends especiales: si el link apunta a un formato
soportado o a una página con metadata, la app lo intenta.

### Navegador integrado

El botón **Navegar** abre un WebView con barra de direcciones. La app observa
las requests de la página y, cuando aparece un video, muestra una tarjeta
**Video detectado** con el botón **Enviar a TV**:

- detecta `.m3u8`, `.mpd`, `.mp4`, `.m4v`, `.webm`, `.mkv`, `.mov` y `.ts`;
- prefiere el primer manifiesto HLS/DASH sobre archivos progresivos;
- ignora los segmentos `.ts` cuando ya vio un manifiesto, para no llenar la
  pantalla de avisos;
- no bloquea ni reemplaza las requests del WebView;
- al tocar **Enviar a TV** se abre la hoja de dispositivos y se usa el mismo
  `StreamResolver`/DLNA/Chromecast/Tizen/webOS que el resto de la app.

La detección es por extensión de URL. No puede descubrir un video que solo
existe como `blob:`/MSE, ni reenviar a la TV las cookies o el login del WebView.
Para contenido con DRM o autenticación estricta, el casteo puede fallar; en ese
caso conviene usar la página con metadata estándar o el botón compartir del
navegador.

## Videos compatibles y descubrimiento

La app acepta cualquier página de la que se pueda descubrir una URL de media.
No existe un meta-tag oficial para HLS; se usan las convenciones
interoperables:

1. **JSON-LD `VideoObject`** con `contentUrl` (y `embedUrl` como fallback).
2. **Open Graph**: `og:video`, `og:video:secure_url` y `og:video:type`.
3. **`<link rel="alternate" type="application/vnd.apple.mpegurl">`**
   (también `application/x-mpegURL`, `application/dash+xml` y `video/mp4`).
4. **`<video>` / `<source>`** con `src` y `type`.
5. RSC/HTML y URLs `.m3u8`/`.mpd`/`.mp4`/`.ts`/`.webm`/`.mkv`.
6. Si el `contentUrl`/`embedUrl` no es media, se sigue una vez y se vuelve a
   buscar dentro del player.

### Compatibilidad

| Formato | Teléfono | Chromecast | DLNA/QLED |
| --- | --- | --- | --- |
| MP4 | ✅ | ✅ | ✅ |
| HLS MPEG-TS claro, audio muxeado | ✅ | ✅ | ✅ (proxy TS local) |
| HLS fMP4/CMAF | ✅ | ✅* | ❌ |
| HLS con audio separado | ✅ | ✅* | ❌ |
| HLS AES-128/SAMPLE-AES | ✅ con claves | ⚠️ | ❌ |
| DASH | ✅ | ✅ | ❌ |
| DRM Widevine/PlayReady | ❌ | ❌ | ❌ |
| `blob:`/MSE sin metadata | ❌ | ❌ | ❌ |

`*` depende de códecs y receptor.

Para DLNA la app remuxea HLS MPEG-TS a un TS chunked (`video/mpeg`) y lo sirve
desde el teléfono. Los archivos directos MP4/TS se envían tal cual. La app
explica el motivo cuando no puede (fMP4, cifrado o audio separado); en esos
casos el video puede seguir viéndose en el teléfono o Chromecast.

Detalle completo y ejemplos de metadata:
[`../docs/STREAM_DISCOVERY.md`](../docs/STREAM_DISCOVERY.md).

## Transmisión

| TV | Método principal | Alternativa |
| --- | --- | --- |
| Chromecast / Google TV | Cast SDK, HLS por el proxy | — |
| Samsung Tizen (2016+) | DLNA (AVTransport) | WebSocket → navegador de la TV |
| Samsung viejo (Orsay) | DLNA, si acepta HLS | Duplicar pantalla |
| LG webOS | SSAP → reproductor nativo | SSAP → navegador / DLNA |
| DLNA genérico | AVTransport | Duplicar pantalla |

La app manda el **HLS directo** a DLNA/Samsung/LG. Para Chromecast usa el
`hlsProxy` del backend cuando existe, porque el receptor por defecto necesita
CORS en los segmentos; si falla, reintenta con el HLS directo.

### Chromecast

- Tocá el ícono de Cast en el reproductor o en la hoja “Elegir TV”.
- El receptor por defecto de Google Cast reproduce HLS.
- Los controles (play/pausa/detener) están en la app y en la TV.
- Si no aparece ningún dispositivo: mismo Wi-Fi, Play Services actualizado y
  aislamiento de clientes del router desactivado.

### Samsung Tizen

La app implementa el protocolo de control remoto de Samsung:

```
wss://<ip>:8002/api/v2/channels/samsung.remote.control?name=<base64>&token=<token>
```

Con la conexión establecida envía:

```json
{
  "method": "ms.channel.emit",
  "params": {
    "event": "ed.apps.launch",
    "to": "host",
    "data": {
      "action_type": "NATIVE_LAUNCH",
      "appId": "org.tizen.browser",
      "metaTag": "https://tu-sitio.com/watch/123"
    }
  }
}
```

- La primera conexión muestra un permiso en la TV. Aceptalo.
- El token queda guardado por IP. Si la TV lo invalida, la app lo borra y
  reintenta.
- Si el puerto 8002 no responde, prueba 8001 (TVs más viejas).
- El navegador de Tizen puede no reproducir HLS. En ese caso usá DLNA o
  duplicación de pantalla.

Más detalles en [`../docs/SAMSUNG_TV.md`](../docs/SAMSUNG_TV.md).

### LG webOS

- La app se conecta a `ws://<ip>:3000` (o `wss://<ip>:3001`).
- Pide emparejamiento con `pairingType: PROMPT`; aceptá en la TV.
- Guarda el `client-key`.
- Intenta `ssap://media.viewer/open` con el HLS.
- Si falla, abre `com.webos.app.browser` en la página compartida.

### DLNA

- Descubre renderers por SSDP (`MediaRenderer`) y lee la descripción UPnP.
- Envía `SetAVTransportURI` + `Play` por SOAP.
- Sondea `GetTransportInfo` para confirmar que la TV empezó a reproducir.
- **Proxy TS local en el teléfono (el que funciona en la QLED)**: la app
  descarga el master/variante HLS, arma la lista de segmentos y le sirve
  a la TV un **MPEG-TS continuo** por HTTP con `Content-Type: video/mpeg` y
  `Transfer-Encoding: chunked`:
  `http://<ip-del-telefono>:<puerto>/s/<sesión>/movie.ts`.
  No hay que bajar el video completo: los segmentos se descargan a medida que
  la TV los lee.
- **Proxy HLS local** (fallback para TVs que sí soportan HLS): la misma sesión
  también expone `m.m3u8` con las playlists reescritas.
- **Reintentos automáticos** en este orden:
  1. TS local (`video/mpeg`),
  2. HLS local (`application/x-mpegURL` / Apple),
  3. HLS directo con `application/vnd.apple.mpegurl`,
  4. HLS directo con `application/x-mpegURL`,
  5. MP4 directo si el enlace lo tiene,
  6. archivo directo (TS/WebM/MKV/MOV) con su MIME.
- Si todo falla con 714/716, la app ofrece abrir el navegador de la TV.

> La QLED Samsung (Tizen 2024) **no anuncia HLS** en su
> `SinkProtocolInfo` (292 protocolos). Sí anuncia `video/mp4`, `video/mpeg` y
> `video/vnd.dlna.mpeg-tts`. El TS local se validó con el kit y después con el
> APK en la TV real. Ver [`../docs/TV_TEST_RESULTS.md`](../docs/TV_TEST_RESULTS.md).
>
> El proxy local requiere misma red, sin aislamiento de clientes. Usa un
> foreground service con wake lock y Wi-Fi lock mientras la TV reproduce, así
> que la pantalla se puede apagar. Si la página publica un TS del servidor, el
> teléfono no participa y no hace falta el servicio.

Algunos HLS tienen URLs de ~2 KB con tokens; varios renderers DLNA devuelven
`716 Resource not found` para ese tipo de URI. Por eso se prueba primero el
proxy local, que le da a la TV una URL corta.

#### Diagnóstico rápido en la TV

| Test | Si funciona | Si falla |
| --- | --- | --- |
| HLS corto: `https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8` | La TV soporta HLS; el problema es la URL larga/tokenizada | La TV no soporta HLS por DLNA |
| MP4: `https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4` | DLNA y la red funcionan | El renderer DLNA no acepta estos enlaces |
| Navegador de la TV (la página compartida) | Usar esa ruta como principal | Probar duplicación de pantalla |

Compartí esos enlaces con la app y elegí la TV. El MP4 se envía como
`video/mp4`; el HLS corto usa el mismo camino que un HLS con token, pero sin
token ni URL larga.

### Duplicación de pantalla

La app no puede activar Miracast por sí sola. Si todo lo anterior falla:

- Samsung: **Smart View** desde los ajustes rápidos.
- LG: **Screen Share**.
- Android stock: **Transmitir pantalla**.

Espeja toda la pantalla del teléfono, no solo el video.

## Alta manual por IP

La hoja “Elegir TV” tiene **Agregar TV por IP**:

- IP de la TV (ej. `192.168.0.49`).
- **Auto** detecta Samsung (8002/8001) o LG (3000/3001).
- También podés forzar Samsung o LG.

El alta manual sirve cuando el router bloquea multicast/SSDP. Para DLNA puro
necesitás que SSDP funcione, porque el `controlURL` de AVTransport viene de la
descripción UPnP.

## Problemas frecuentes

| Síntoma | Qué probar |
| --- | --- |
| La TV no aparece | Misma red, desactivar aislamiento de clientes/AP isolation, cargar la IP a mano |
| Samsung no abre el navegador | Aceptar el permiso en la TV; probar DLNA; revisar que el puerto 8002 responda |
| DLNA error 714/716 | La TV no acepta HLS; usar navegador o duplicar pantalla |
| Chromecast no aparece | Play Services, misma red, reiniciar el router/telefono |
| “No se pudo resolver” | La página no expone un video compatible o el servidor está bloqueado |
| Video vence | Volver a abrir el link; si la página expone un HLS estable, se resuelve uno nuevo |
| LG pide emparejar de nuevo | Borrar datos de la app o volver a agregar la TV |

## Arquitectura

```
app/src/main/java/ar/wss/castea/
├── MainActivity.kt / CasteaAppUi.kt   # entrada, share intent, navegación
├── AppContainer.kt                     # composición de dependencias
├── model/                              # StreamInfo, TvDevice
├── resolve/
│   ├── LinkExtractor.kt               # texto compartido → URL/ID
│   ├── HtmlParser.kt                   # RSC/HTML → m3u8/og:*
│   ├── StreamJsonParser.kt             # JSON con media → StreamInfo
│   └── StreamResolver.kt               # orquesta todo
├── cast/
│   ├── Ssdp.kt / Upnp.kt               # descubrimiento
│   ├── DlnaController.kt / Soap.kt     # AVTransport
│   ├── SamsungTvClient.kt              # Tizen WS
│   ├── LgWebOsClient.kt                # webOS SSAP
│   ├── CastManager.kt                  # Chromecast
│   └── TvDiscovery.kt                  # merge SSDP + manuales
├── core/                               # OkHttp, preferencias
└── ui/                                 # Compose, tema, pantallas
```

## Tests

```bash
JAVA_HOME=/ruta/al/jdk ./gradlew :app:testDebugUnitTest
```

Cubren:

- extracción de links y deep links,
- parseo de JSON del backend, arrays y errores,
- parseo de HTML/RSC, JSON-LD, Open Graph y `<link>`/`<source>`,
- detección de media del navegador y prioridad manifiesto/archivo,
- resolución de páginas y fallback de API,
- SOAP/DIDL y escapes,
- descripciones UPnP y respuestas SSDP.

## Seguridad y privacidad

- No hay cuenta ni analytics.
- `allowBackup=false`.
- Los tokens de Samsung/LG, el progreso y los links recientes quedan en
  `SharedPreferences` local.
- La app habla HTTP con la LAN (DLNA) y WSS con certificado autofirmado
  (Samsung); por eso `usesCleartextTraffic=true` y se acepta el certificado de
  la TV **solo** en el cliente HTTP local.
- No se guardan los HLS en el catálogo: expiran.

## Firma y actualizaciones

El keystore y `keystore.properties` están fuera de git. Guardá una copia del
keystore: Android no permite actualizar una app con otra firma. Si se pierde,
hay que desinstalar y reinstalar.

`keystore.properties`:

```properties
storeFile=keystore/lanzar-release.jks
storePassword=...
keyAlias=lanzar
keyPassword=...
```

## Limitaciones conocidas

- No reproduce DRM; hace falta integrar Widevine/PlayReady y licencias.
- DLNA no estandariza HLS; la compatibilidad depende del modelo.
- El navegador de Tizen puede no reproducir HLS.
- No hay controles de calidad/velocidad en la UI; ExoPlayer elige la variante.
- No hay app nativa para Tizen/webOS; se usan los protocolos de la TV.
- La app no puede encender la TV ni activar Miracast.
- El navegador detecta media por extensión de URL; `blob:`/MSE, DRM y sitios que
  bloquean WebView no son detectables.
- El WebView no comparte cookies/login con DLNA/Chromecast: un enlace privado
  puede requerir una URL pública o un proxy con cookies.
- El APK es grande (~23 MB debug) porque incluye Media3 y Cast.
