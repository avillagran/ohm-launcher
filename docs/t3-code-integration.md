# Integración t3-code nightly (investigación y puente)

Estado al 2026-10-13: lectura verificada de verdad contra el servidor local;
**envío bloqueado** (ver abajo). Puente en `omarchy-link/t3_bridge.py` como
**módulo autónomo**: no requiere link_server ni ningún proceso de Link; habla
directo con el servidor t3 local. Decisión de diseño (2026-10-13): la
integración con t3 no depende de Omarchy-link — los endpoints `/t3/*` que
existieron brevemente en link_server fueron eliminados. Link conserva su rol
propios: temas/fondos y sincronización de entornos/hosts Herdr ya conectados.

## Vía verificada: API REST en loopback con Bearer + header de protocolo

`t3` (v0.0.46-nightly.20261013.3042) expone REST en `127.0.0.1:3773`. **El
header `x-t3-orchestration-protocol: 2` es obligatorio** sin él los endpoints
devuelven 400/HTML aunque el token sea válido.

| Operación | Endpoint | Estado |
|---|---|---|
| Lista de hilos | `GET /api/orchestration/shell` | ✅ verificado real |
| Snapshot+mensajes de un hilo | `GET /api/orchestration/threads/:id/bounded` | ✅ verificado real (`projection.messages`, rol+texto) |
| Historial paginado | `GET /api/orchestration/threads/:id/history` | ⚠️ exige parámetros de cursor (`view=conversation` no basta); no usar |
| Enviar mensaje | REST `POST /api/session/:id/prompt` | ❌ no existe en esta versión (404, confirmado en strings del binario y en vivo) |
| Enviar/suscribir | WS `/ws?wsTicket=...&orchestrationProtocol=2` | ❌ handshake OK (101 con el query param) y envelope `{_tag:"Request",id,tag,payload}` reconocido, pero cualquier tag válido cierra la conexión con 1011; requiere registro de entorno del cliente que el protocolo no documenta |

Auth: token Bearer emitido una vez con
`t3 auth session issue --token-only --ttl <duración> --label omarchy-link`
(scopes amplios por defecto; conviene TTL corto), persistido en
`XDG_DATA_HOME/omarchy-link/t3/token` (0600, sin symlinks, revocable en
memoria). Ticket WS: `POST /api/auth/websocket-ticket` (TTL ~5 min).
`T3_ACP_MCP_AUTHORIZATION` no sirve para la REST (401 verificado).

## Puente implementado (omarchy-link)

- `t3_bridge.py` (stdlib `urllib`): `threads()`, `last_messages()` (vía
  `/bounded`, tolerante a forma de respuesta), `open_client()`/`open_web()`
  (devuelven comando/URL sin ejecutar). `send()`/`wait()`/`reply()` levantan
  `T3BridgeError("...WS orchestration v2")` hasta que se implemente el envío.
- Consumo: cualquier proceso local puede importar `T3TokenStore`/`T3Bridge`
  (token persistido en `XDG_DATA_HOME/omarchy-link/t3/token`, aunque la ruta
  es configurable por constructor si se prefiere otro data dir).
- Validación estricta de IDs antes de interpolar en URL; rutas en constantes.

## Abrir en el cliente

- Desktop: `t3 app <ruta-del-proyecto>` (no hay deep-link `t3://` registrado).
- Web: `http://127.0.0.1:3773/`.

## Próximos pasos para el envío (cuando se retome)

1. La vía soportada de envío es el stream WS orchestration v2: conexión
   `/ws?wsTicket&orchestrationProtocol=2`, frames JSON
   `{_tag:"Request",id,tag:"orchestration.<op>",payload}`, tags de operación
   `orchestration.subscribeShell` / `orchestration.dispatchCommand` /
   `orchestration.launchThread` (mapeo verificado en el bundle cliente).
2. Falta descubrir el registro de entorno que exige el servidor (el cliente
   web pasa `clientSurface`, `connectionMethod`, `clientDeviceType`, etc. y
   gestiona environments vía connection broker; sin eso el servidor cierra
   1011). Opción alternativa: pedir a t3-code documentación/exponer una REST
   de envío estable, o usar el endpoint MCP `/mcp` con credencial por hilo.
3. Al implementarlo: prueba real con hilo desechable + TTL corto; nunca enviar
   a hilos de producción sin confirmación del usuario.

## Transporte nativo Android (lib-t3-rust), 2026-10-16

El teléfono puede usar la lib Rust oficial
[lib-t3-rust](https://github.com/avillagran/lib-t3-rust) como transporte en
lugar del `HttpURLConnection` casero. La conexión sigue siendo **directa**
teléfono↔servidor t3; la lib sólo sustituye el cliente HTTP.

- **Rev pineado**: `app/src/main/cpp/t3-protocol.REV` (git SHA de
  lib-t3-rust, checkout exacto). Para actualizar la lib: borrar/ajustar ese
  archivo y correr el script de nuevo.
- **Build**: `bash tools/build-t3-protocol.sh`. Clona/fetchea en
  `~/.cache/ohm-t3-protocol/lib-t3-rust`, hace `git checkout <rev pineado>`,
  copia `include/t3_protocol.h` a `app/src/main/cpp/include/` y compila con
  `--locked` (Cargo.lock del repo) usando los toolchains LLVM del NDK
  28.2.13676358 (`<triple>24-clang[++]` + `llvm-ar`, `-D__ANDROID_API__=24`).
  Salida: `app/src/main/cpp/prebuilt/<abi>/libt3_protocol.a`.
- **ABIs**: `arm64-v8a` y `x86_64` son obligatorios (teléfono del usuario /
  tests y emulador). `armeabi-v7a` e `x86` se compilan solo si
  `rustup target add` puede instalarse; si no, el CMake omite `libt3jni` en
  esos ABIs y el fallback Kotlin cubre la banda t3 sin cambios.
- **Cadena JNI**: `app/src/main/cpp/t3jni.c` (shim byte-array UTF-8 → C ABI
  `t3_client_new/call/string_free/client_free`, copia el resultado antes de
  liberarlo) → `T3ProtocolClient.kt` (object thread-safe: handle único
  sincronizado, `connectBearer` reutilizado por (base,token) — es
  **stateless en red**, sólo valida/guarda la credencial; `request` exige
  conexión previa — sin ella el C ABI responde `not_connected`).
- **Contrato real del C ABI** (verificado en `src/ffi.rs`): comandos JSON
  `connectBearer{httpBaseUrl,token}` / `request{method,path,protocol:bool}` /
  `disconnect`; respuesta `{"ok":true,"data":...}` (documento JSON ya
  decodificado, re-serializado por Kotlin) o `{"ok":false,"error":"code"}`.
  Códigos estables mapeados en `LinkQrT3DirectClient`: `unauthorized`→401,
  `not_json`→SPA/HTML, `malformed`→Malformed, resto (`unreachable`,
  `http_*`, `too_large`, `unsupported_encoding`…)→Unreachable. El Rust exige
  `Accept-Encoding: identity` (rechaza gzip servido a pesar de la petición).
- **Rewire**: `LinkQrT3DirectClient` usa el nativo cuando
  `T3ProtocolClient.nativeAvailable` (carga de `t3jni` con try/catch) y
  conserva el transporte HttpURLConnection inyectable como fallback (tests
  JVM y ABIs sin archive). El body nativo pasa por los mismos
  `LinkQrStrictJson` + decoders bounded (`LinkQrT3.parseShell/parseBounded`);
  esos decoders no se reescribieron.
- **Pendiente**: prueba en hardware (Xiaomi arm64-v8a) contra el t3 desktop
  real; verificación de que `libt3jni.so` empaqueta y carga en el APK.

## Riesgos

- API nightly sin garantía de estabilidad; validar tras cada `t3 update`.
- Rutas inexistentes devuelven el HTML del SPA con 200: el puente valida
  Content-Type JSON.
- HTTP plano en loopback; no exponer en red (`--tailscale-serve` si se
  requiere remoto).
- El token concede scopes amplios: TTL corto y revocación (`t3 auth session
  revoke`) al terminar pruebas.
