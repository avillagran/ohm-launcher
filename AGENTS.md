# Requisito vigente — Link independiente y OmaBridge (2026-11-01)

Omarchy-link es una herramienta independiente y no debe depender de Flux. Se pueden
adoptar mejoras técnicas de Flux sin vincular su identidad, transporte, runtime o
grants al funcionamiento de Link. La integración deseada para conectar dispositivos
es OmaBridge (`avillagran/omabridge`), con consentimiento y capacidades por servicio,
y el mayor alcance justificable con Google Play. No inferir una prohibición de Play
sólo por tratarse de una función remota; revisar APIs y políticas por función.

OmaLauncher puede integrarse directamente con Ohm (aclaración del usuario,
2026-11-04), incluyendo su motor y sistema de widgets; no está limitado a servir
como referencia. Conservar licencia MIT/atribución y el menú y demás elementos de
Ohm. Las capacidades incompletas del adaptador actual son trabajo de implementación,
no prohibiciones de MIT ni de Google Play. El handoff histórico siguiente no sustituye estos
requisitos actuales, en particular sus referencias a un motor Flux para Link.

Omi se simplifica a avisos de trabajos de o3 agrupados por tipo; tocar un aviso abre
o3. Ocultar las vistas complejas de sesiones/terminales/respuestas como entrada
predeterminada de Omi. Su badge no debe depender de Herdr ni de Flux. Prioridad:
estabilidad de accesibilidad. Distinguir autorización guardada por Android de
conexión viva del servicio, conservar el componente entre ediciones y no volver
a pedir autorización sólo porque una instancia esté desconectada. Nunca restaurar
permisos mediante ajustes privilegiados o una preferencia local que suplante a Android.

# OhmLauncher: handoff Play Omi/Herdr y Themes (2026-10-04)

## Objetivo y estado real

Checkpoint local para continuar en otro entorno; **integración incompleta y sin E2E**. La primera prueba prioritaria es abrir Omi en el escritorio → ver instancia/agente Herdr → responder a un destino vigente → verificar receipt nativo `settled`. Themes cifrados sigue como requisito siguiente. No sustituir respuestas por terminal/keys/prompt libre ni terminar sólo con catálogo/fixtures.

Android es nativo Kotlin; no Flutter ni otra app Flux. PC usa servicios de `../omarchy-link`, con motor oficial Flux gestionado internamente, sin GUI/requisito de instalar Flux aparte. Temas/fondos y funciones propias siguen siendo Link. Este repo está en `main`; base anterior al checkpoint: HEAD `df36c993305849caa7ff352a090ef400e5fe02fb`, tree `b07dce32813fde594ac076aeb27e1250ccd41aff`. La copia embebida Link diverge: no sobrescribirla desde el repo hermano.

El usuario declara una segunda versión aprobada por Google Play. Conservar ese baseline y trabajar con capacidades granulares, consentimiento y privacidad; no afirmar correspondencia de esa aprobación con un artefacto/versionCode local sin evidencia Console. No modificar Console ni publicar/subir AAB/APK por este checkpoint.

## Código que se estaba completando

- `DistributionPolicy.kt`: allowSecureLink/allowHerdr/allowSecureThemes separados de capacidades DIRECT existentes. Play conserva las restricciones de clipboard/files/control amplio; no habilitar todo Flux por quitar un guard visual.
- `FluxWire.kt`, `FluxControlFrames.kt`: Play anuncia y decodifica sólo pairing y `flux.herdr`; demás paquetes siguen rechazados. Native Flux paired/open/current obligatorio, bounds por tipo. Discovery Play descarta endpoints legacy. Revisar el responder: aún anuncia ambos dialectos, aunque Play sólo admite Herdr nativo.
- `FluxSession.kt`, `FluxIdentity.kt`, `LinkSecure.kt`: consentimiento por PC/certificado existente, TLS autentificado/pinning/comparación humana, decrypt CMS AES-GCM/RSA-OAEP y firma RSA del sobre entero con challenge vigente. No exportar keys. Un documento inválido no actualiza challenge; close revoca acceso. Foreground Play sin FGS; onStop libera responder. DIRECT conserva sus funciones baseline.
- `FluxHerdr.kt`: contrato estructurado catálogo/agente/receipt, límites, typed palette/hash; no salida terminal tratada como conversación/approval. Reply firmado por operación/instancia/ID/sesión/owner/contenido; consulta de receipt firmada sobre ID persistido. Upstream sólo ACK `sent`, que no significa `delivered`.
- `HerdrStore.kt`: store separado de notificaciones. Journal privado `filesDir/herdr/pending-v1.json`, borrador e ID estable antes de envío. Tras intentar, conserva sólo metadatos/ID, sin cuerpo. Recreación/reconnect no reenvía ni crea otro UUID para la misma intención incierta. Owner/cert/destino cambiado elimina borrador y conserva intentos para inspección. First-write permit en memoria consume un único envío; sólo receipt con sesión/owner exactos resuelve un intento. TTL/source stale bloquea respuesta.
- `MainActivity.kt`, `NativeLauncherView.kt`, `OmiAvatarView.kt`, `DesktopConfigEditor.kt`: avatar/widget Omi, navegación dinámica instancia→agente→detalle→respuesta, consentimientos por PC, journal, selección nativa de Themes y aplicación de paleta. Menús reconsultan identidad actual; revalidar callbacks/detalle al retomar. Geometry Omi adaptada del asset autorizado, atribución en `assets/omi-attribution.txt`; revisión de licencia de material derivado/publicación pendiente, no asumir permiso nuevo.
- `OmarchyHttpLink.kt`, `LauncherSettingsStore.kt`, `PeerConfigEditor.kt`, `LauncherSettings.kt`, `OmarchyPeerClient.kt`, `LocalApiServer.kt`, `OmarchyQrActivity.kt`, `OmarchyQr.kt`: QR HTTP separado de TLS. Token nuevo/rotado se persiste; éxito sólo después de ACK real y endpoint bound. Intent QR se consume después de escritura durable; owner de Activity y generación invalidan callbacks/escrituras antiguas. Fetch Theme HTTP tardío queda fenced. Clipboard DIRECT requiere ACK+opt-in, Play no lo activa.

Play guarda consentimiento en SharedPreferences privadas `ohm_secure_link_access`; transporte y acceso por PC/certificado están desactivados hasta opt-in. Fallo al guardar revocación cierra acceso actual y se informa; comprobar restauración tras recreación/error de disco al retomar. No confundir consentimiento local con grants del PC. Instalar la app no concede grants automáticamente.

La nueva sincronización segura aplica **paleta declarativa validada/hash**, nunca QML/source/código ni PluginRepository. Conserva plugins baseline separados y no oculta funciones al reviewer. Catálogo seguro ya usa selector nativo, pero preview es null e imágenes/fondos cifrados todavía faltan. HTTP con token se conserva para compatibilidad; **no es cifrado ni acredita nueva sincronización segura Play**.

## Transporte/owner PC y límites

Flux pin0.10.1 `1605304ac1bf6b132472fa248238be3d05ff1899`, upstream intacto, sin upgrade0.11 ni fork. Link administra el proceso normal `[fluxd]`, pin/checksum/lifecycle; no usar `--headless` como ruta LAN. Broker mediante `HERDR_SOCKET_PATH`, UID/PID y peer/certificado único, detalles cifrados para ese certificado. Control global upstream no está activado: necesita control específico válido y broker firmado que niega operaciones genéricas. Ver AGENTS del repo Link para campos/capacidades.

Owner nativo exacto perfil/sesión/lease/live_session, selección explícita de instancia/agent_session y entrega mailbox durable. No fallback `agent.prompt`/keys/terminal, no grants/credenciales nuevos por inferencia. `queued`, `claimed`, IPC OK, TCP1716 o ACK no prueban recepción. El backend instalado sólo resuelve owner canónico Bot Chat; demás sesiones no tienen resolver genérico verificado.

No push/PR/publicación, instalación/reinicio, nuevos pairing/trust/grants/firewall sin alcance específico. La transferencia antigua de cinco QML/JS fue denegada y agotó retries; no repetir ni usar vía alternativa. Los commits de este checkpoint son locales. Fuente Flux, snapshots previos, credenciales y producción se conservan.

## Validaciones y artefactos al parar

2026-10-04 ~22:24 UTC: Xiaomi23090RA98G en ADB autorizado (dos transportes del mismo teléfono). Flux IPC PC disponible0.10.1, `devices=[]`, todos11grantsfalse, incluidos Herdr/control/terminales. **ADB disponible no equivale a pareo TLS**. No nuevo certificado pareado/owner seleccionado, mensajes personales, grants, instalación ni prueba UI/E2E en esta fase.

- `python3 tools/validate_flux_glue.py --bindings`: **158 JUnit exit0** y bindings cambiados compilados contra cache/SDK36, JVM256/384MiB, tests128MiB. Último pase anterior sólo a docs/build; fuentes Kotlin finales incluidas. No equivale a render/hardware. Durante preparación se corrigieron getter BC CMS y expectativa antigua de capabilities Play; no quedan esos fallos.
- Build completo que ya estaba activo al solicitar handoff: `CMAKE_BUILD_PARALLEL_LEVEL=1 ./gradlew --offline --no-daemon --max-workers=1 -Dorg.gradle.jvmargs='-Xmx768m -Dfile.encoding=UTF-8' :app:assemblePlayRelease :app:bundlePlayRelease` → **exit0, BUILD SUCCESSFUL en1m23s**. Kotlin/Java/dex/native/package/lintVital/signing incluidos; sin descargas, instalación o nuevo build DIRECT.
- APK Play: `app/build/outputs/apk/playRelease/app-playRelease.apk`, 56,845,285 bytes, SHA256 `888c212b0a1d69f05a4b69d9ea6d4e2d20c466d44c0bc0b9c95a6df9f32b8e2e`.
- AAB Play: `app/build/outputs/bundle/playRelease/app-playRelease.aab`, 52,469,466 bytes, SHA256 `e1351100ac576740221652657f93e4d7f080ccfa256afd03c47462e86da81c31`.
- Package `cl.villagranquiroz.ohm_launcher`, **0.0.8/c14**, min24/target36, ABI arm64-v8a/armeabi-v7a/x86/x86_64. APK `apksigner verify` exit0; certificado SHA256 `5ca383d6cf8eb6458c4727274773af3ed59ff7cb33bcf5a3dd4b3a927b774140`, coincide con APK DIRECT0.0.7/c13 preservado de la fase instalada anterior. No se volvió a extraer la firma actual del teléfono en este checkpoint: verificar antes de update. No atribuir ese certificado a la firma Play App Signing sin evidencia.
- AAB `jarsigner -verify` exit0 (`jar verified`), con avisos de certificado propio sin cadena/timestamp y diferencias JarFile/JarInputStream por orden de manifest/entradas. Falta validación bundletool/instalación de splits; no afirmar apto para upload sólo por ese comando.
- Manifest combinado Play comparado con manifest localv12: **ningún permiso/componente agregado o quitado**, conserva cleartext=true y allowBackup=false. Sin CAMERA ni FGS ni almacenamiento amplio/SMS. RECORD_AUDIO/biometría/navigation accessibility ya pertenecen al baseline local y no se concedieron. La nueva ruta usa TLS/CMS; compatibilidad cleartext existente debe describirse como tal.
- Sintaxis helper y diff-check ambos repos: exit0 antes de docs. Link JS ambos exit0, sin render Qt. Suite completa216 Python anterior **no cubre últimos edits Link**. Pase nuevo21 Python contiene1 error de fixture nativo (`adapter.deliver` debe ser `admit`),20 pasan; no receipt settled real ejecutado aún. La API real fue consultada contra perfil temporal vacío (owner=None/receipt=None), sin envío.

AAB baseline preservados en `playstore/release/artifacts`: v11/0.0.5 SHA256 `9de736358eaf100d3f9c99655d12fc15fa96b59b384e79501b3be47895acbd1b`; v12/0.0.6 SHA256 `27bd62657c6aafa3a96fad92ce0a4386dddbfc2a31065987435cd446c30499fe`. No se conoce cuál corresponde a la segunda aprobación declarada. No cambiar esos archivos. Artefactos/caches/keystores no forman parte de este commit; preservar builds localmente. `omarchy-themes.md` es untracked preexistente/ajeno, intacto y excluido.

- **Fixes E2E reales (logcat del Xiaomi)**: (1) `HttpURLConnection` negocia gzip por defecto y no descomprime → t3 devolvía body gzip → Malformed; fix: `Accept-Encoding: identity` + GZIPInputStream/InflaterInputStream. (2) IDs reales `thread:provider:codex:native-thread:<uuid>` miden 73 chars y el límite del decoder era 64 → Malformed persistente; fix: regex `{5,127}` y label id 128, test con el ID real. Relay LAN ahora es servicio systemd de usuario `t3-lan-relay.service` (sobrevive a cierres de app).

## Avance 2026-10-13 noche 2 — gestor de entornos t3 (banda propia)

- **Requisitos del usuario (4)**: banda t3 separada ("Aún falta configurar" + engranaje a la derecha); configuración estilo Omarchy in-place (PROHIBIDO abrir ventana nueva) con botón "Agregar Entorno" → cámara QR; gestor con editar/eliminar sincronizado con omarchy-link.
- **Lado Link/PC**: `t3_envs.py` (store privado 0600, ≤16 entornos, ids hex16), endpoints `/t3/envs` + upsert/delete en link_server, ops `t3.envs.list/upsert/delete` en daemon Rust con NUEVO GRANT `t3.envs` (opt-in en SecureLinkPanel; el teléfono lo pide en pair.begin), `make_t3_env_qr.sh` (QR JSON `ohm.t3env.v1`). Suite Link **318 tests**, Rust 41+45 verde.
- **Lado Android**: banda t3 con engranaje (icono de acción en OmiAgentDialogRow), `OmiT3EnvironmentsPanel` (gestor in-place OmarchyDialogBuilder: lista, editar nombre/URL/token, eliminar, "Agregar Entorno"→cámara IN-PLACE vía `LinkQrLiveScannerView` extraída de LinkQrScannerActivity — Camera2, no CameraX), `LinkQrT3EnvStore` (prefs `ohm_t3_envs`, migración one-time desde config única vieja), sync: PC gana primer `list`, upsert/delete replican best-effort, copia local offline; lectura de hilos sigue DIRECTA por entorno. Grant `t3.envs` en pair.begin. Build Play exit0; 16/16 tests t3.
- **Deploy hecho**: daemon Rust rebuilt y corriendo (8754/8755, con t3.envs), link_server reiniciado (env store verificado: entorno "Escritorio" creado con URL http://192.168.1.177:3773), relay LAN 3773 activo (200). **APK NO instalado: el teléfono cayó de ADB justo antes del install.**
- **Pendiente usuario**: (1) reactivar ADB inalámbrico para que instale el APK; (2) al abrir Omi, el sync de entornos necesita grant `t3.envs` → re-parear el peer Link (checkbox nuevo en el panel del PC) o aprobar el grant; (3) alta de entornos escaneando QR generado con `./make_t3_env_qr.sh "Nombre" "http://IP:3773"`.

## Avance 2026-10-13 noche — panel t3 DIRECTO (corrección de arquitectura)

- **Decisión del usuario**: la conexión teléfono↔t3 es **directa**; Omarchy-Link es sólo "apoyo" (pairing/IP), no mediador. El host t3 del panel Omi fue re-hecho: `LinkQrT3DirectClient.kt` (HttpURLConnection, header `x-t3-orchestration-protocol: 2` + Bearer, valida Content-Type JSON, soporta http/https), `LinkQrT3Endpoint.parse` (rechaza loopback; default puerto 3773), `LinkQrT3ConfigStore` (SharedPreferences `ohm_t3_client`: base_url+token, clear al desvincular). Config en el teléfono: URL + token (emisor: `t3 auth session issue --token-only --ttl 30d`). Ops t3 eliminadas del canal mTLS Link (`READ_OPERATIONS`/`validateParams` limpios). Build exit0; 10/10 tests.
- **Deploy pendiente**: APK con panel directo NO instalado aún (teléfono salió de ADB). t3 del usuario: el servicio `t3code` escucha 127.0.0.1:3773; relay LAN activo `192.168.1.177:3773 → 127.0.0.1:3773` (python, sin cifrar; token Bearer sigue exigiéndose). Token 30d en `~/.local/share/omarchy-link/t3/token`; QRs en `/tmp/t3-url-qr.png` y `/tmp/t3-token-qr.png`.
- El daemon secure-link local (8754/8755) y los endpoints `/t3/*` de link_server siguen existiendo (tests verdes) pero el teléfono ya no los usa; si se quiere reducir superficie, revertir esos cambios (working tree).
- El servidor t3 del Omarchy PC (192.168.1.31) NO tiene t3 instalado; el puente t3 apunta a 127.0.0.1:3773 local por host.

## Avance 2026-10-13 tarde — panel t3 en Omi del teléfono

- **UI Android** (ohm-launcher): nuevo host "t3" en `LinkQrConnectActivity`/`LinkQrOmiActivity` (la sección Omi que el usuario ve, junto a Herdr y shell): `LinkQrT3.kt` (decoder bounded, ops `t3.status`/`t3.threads`/`t3.thread`), lista de hilos, detalle de mensajes (mismo patrón que Herdr), hint de configuración si no hay token, "Open in client" (navegador a `http://<pc-ip>:3773`). Sin capability Flux nuevo: viaja por el canal mTLS Link existente con grant `herdr.read` (misma clase de confianza que herdr.read). Build `assemblePlayRelease` exit0; 7 tests JUnit nuevos. APK instalado en el Xiaomi (datos conservados).
- **Lado Link**: endpoints `/t3/status|threads|thread` reexpuestos en link_server.py (solo lectura, guarda loopback+token; status devuelve `configured:false` con 200 si no hay token/t3 caído). Suite Link **308 tests exit0**.
- **Lado Rust** (secure-link daemon): ops `t3.*` servidas reenviando a los endpoints loopback de link_server (cliente HTTP std, sin deps nuevas); grant `herdr.read`; validación estricta de params. Tests: 13 nuevos (t3_read 11, core 2). Daemon release compilado y corriendo (0.0.0.0:8754/8755).
- **Pendiente/usuario**: abrir Omi en el teléfono (activity no exported; no se puede lanzar por ADB) y verificar que el host t3 lista hilos cuando el t3 desktop esté abierto (127.0.0.1:3773). Token t3 de 30d persistido en `XDG_DATA_HOME/omarchy-link/t3/token` (revocable con `t3 auth session revoke`).
- Nota: el servidor t3 del usuario escucha sólo mientras el desktop/app está abierto; con t3 cerrado el panel muestra "no configurado/no disponible" (fail-closed, correcto).

## Avance 2026-10-13 (goal Fase 1 completada + Fase 2 parcial)

- **Fase 1 (completa)**: docs de privacidad reescritas según flujo real (`playstore/data-safety.md`, `playstore/legal/privacy-policy.html`, `playstore/CHECKLIST.md`); respuestas de Play Console marcadas "debe revisarse en Console" sin modificar Console. Investigación t3 documentada en `docs/t3-code-integration.md`.
- **Puente t3**: `omarchy-link/t3_bridge.py` es **módulo autónomo** (sin endpoints en link_server; decisión del usuario: t3 no depende de Omarchy-link). Lectura real verificada contra el servidor local (`shell` + `bounded`, header `x-t3-orchestration-protocol: 2` obligatorio). **Envío bloqueado**: las rutas REST de prompt no existen en 0.0.46-nightly (404) y el WS orchestration v2 cierra 1011 sin registro de entorno del cliente; `send()/reply()` levantan T3BridgeError explícito. Token de corto TTL persistido en `XDG_DATA_HOME/omarchy-link/t3/token`.
- **Fase 2 (parcial, teléfono)**: APK Play 0.0.8/c14 reinstalado por ADB con datos conservados (firma `5ca383d6…` verificada idéntica local/instalada). Pareo TLS real completado: Xiaomi 23090RA98G `paired: true`, grants herdr/herdrControl activos, fluxd 0.10.1 gestionado arriba. Instancia real "Omarchy PC" online en Link con agentes hermes reales visibles.
- **Bloqueo Fase 2 final**: el bind de owner exige sesión **"Bot Chat" live** (`bot_live_delivery_consumer=True`) en `~/.hermes`; no hay ninguna activa. Falta que el usuario abra su Bot Chat de hermes (o autorice un consumidor de prueba) para completar reply firmado → receipt settled.
- **Validaciones**: suite Link 301 tests exit0 (test_panel_herdr fix "secure", fixture test_herdr_targets_http con T3BridgeError en namespace); JS panel OK; diff-check OK. `validate_flux_glue.py` sigue bloqueado por cache Gradle sin kotlin-stdlib 2.2.20.
- Suite completa Link 216→**301** tests (puente t3 + fixes). Sin push/PR/Console.

## Avance 2026-10-13 (goal activo, Fase 1 completada)

- Docs de privacidad reescritas según flujo real: `playstore/data-safety.md` (rutas TLS/CMS cifradas vs HTTP token sin cifrar, retención/borrado, replies hacia PC→proveedor AI), `playstore/legal/privacy-policy.html`, `playstore/CHECKLIST.md`. Respuestas de Play Console marcadas como "debe revisarse en Console", sin modificar Console.
- Integración t3-code nightly investigada y documentada en `docs/t3-code-integration.md`: API REST loopback `127.0.0.1:3773` con Bearer (`t3 auth session issue`), rutas de hilos/prompt/wait; descartado `/mcp`.
- Puente implementado en repo Link: `t3_bridge.py` + endpoints `/t3/threads`, `/t3/thread?id=`, `/t3/reply` en `link_server.py`, con tests. Suite Link **300 tests exit0**. Fix a `test_panel_herdr.js` (pestaña "secure" nueva) y al fixture `test_herdr_targets_http.py` (namespace cerrado: añadir `T3BridgeError`).
- BLOQUEO: `tools/validate_flux_glue.py` no corre — el cache Gradle ya no tiene `kotlin-stdlib 2.2.20` (podado; no hay download por política offline). Código Kotlin sin cambios en esta fase; reintentar cuando el cache vuelva a tener el jar.
- Pendiente Fase 2 (requiere autorización explícita del usuario): prueba real PC del puente con token emitido, y corte vertical teléfono→Flux TLS→Link→owner→receipt settled.

## Próximo trabajo concreto

1. Corregir el test nativo Link conocido y probar admisión/claim/settled con owner/consumer de prueba, datos sintéticos y API instalada real. Completar UI de mapping y selección exactos sin autogrants. Mantener revocación/source_lost/fencing.
2. Comprobar UI/emulador/hardware actualmente disponibles por lectura antes de pedir setup. APK Play completo ya existe: no reconstruir por rutina. Autorización permanente del usuario (2026-11-04): instalar en el Xiaomi, sin pedir confirmación, cada APK compilado y verificado (misma firma, permisos idénticos), con `adb install -r` para conservar datos/HOME y sin conceder permisos. No usar desinstalación anterior como autorización de borrar datos ahora.
3. Confirmación humana TLS/código/certificado y setup owner/capacidades son bloqueos reales pendientes. No aprobarlos en nombre del usuario. Ejecutar corte vertical teléfono→FluxTLS→Link→owner sintético→receipt settled y avatar/pendientes/detalle; probar desconexión/reconnect/lease cambiado y resultado incierto sin resend.
4. Completar Themes seguros: preview/fondos tipados (bounds/MIME/hash), aplicación/reconnect/ACK y prevención de respuestas tardías. No enrutar datos hacia ejecutables/plugins. Revisar diálogo de detalle ante cambio de identidad y fallo de persistencia/recreación; compilación no prueba ese flujo UI.
5. Redactar Data Safety/retención/borrado/datos enviados a PC/proveedor AI según flujo real y baseline, sin cambios Console. Políticas oficiales verificadas: https://support.google.com/googleplay/android-developer/answer/16559646 y https://support.google.com/googleplay/android-developer/answer/10144311 . No prometer aprobación automática.

Checks ligeros: `python3 tools/validate_flux_glue.py --bindings`; `git diff --check`; suites Link desde su repo. Build siguiente sólo cuando cambie código o falle artefacto: mismo comando Gradle acotado arriba; DIRECT usa `:app:assembleRelease` si su alcance sigue requerido. `key.properties` existente es privado: nunca imprimir/stagear sus contenidos. Serializar builds/tests y respetar RAM/swap/TTFX/recovery, sin stress/emulador nuevo ni descargas implícitas.

## Avance 2026-10-16 — transporte nativo t3 (lib-t3-rust)

- Dependencia oficial https://github.com/avillagran/lib-t3-rust como transporte de la banda t3. Rev pineado en `app/src/main/cpp/t3-protocol.REV`; build con `bash tools/build-t3-protocol.sh` (clone cache `~/.cache/ohm-t3-protocol`, toolchains LLVM del NDK 28.2.13676358, `--locked`, API 24) → `app/src/main/cpp/prebuilt/<abi>/libt3_protocol.a` (arm64-v8a + x86_64 obligatorios; armv7/x86 best-effort).
- Shim JNI `app/src/main/cpp/t3jni.c` (byte arrays UTF-8; copia antes de `t3_string_free`) + `T3ProtocolClient.kt` (handle único sincronizado; `connectBearer` stateless en red, `request` exige conexión; nunca loguea token). CMake omite `libt3jni` en ABIs sin archive (fallback automático).
- `LinkQrT3DirectClient` usa el nativo cuando `T3ProtocolClient.nativeAvailable`; conserva el HttpURLConnection inyectable (tests JVM, ABIs sin lib). Body nativo sigue por `LinkQrStrictJson` + decoders bounded. Errores estables del C ABI mapeados: `unauthorized`/`not_json`/`malformed`/resto→Unreachable.
- Docs: sección nueva en `docs/t3-code-integration.md`. **Pendiente: prueba en hardware** (Xiaomi arm64-v8a) contra t3 desktop real y verificación de carga de `libt3jni.so` en el APK.

## Filesystem safety in tests (2026-11-05 incident — non-negotiable)

On 2026-11-05 `LinuxGuestInstallerTest` planted a fixture symlink `case/escape -> /` and then cleaned
up with `File.deleteRecursively()`, which follows links: it wiped `/home/node` on NODE, twice.

- Tests never delete directory trees: no `File.deleteRecursively()`, `rm -rf`, `Files.walk` deletes or
  any link-following delete. `deleteTreeNoFollow()` is a deliberate no-op; test temp files stay under
  `app/build/test-sandbox` and go away with `gradle clean`. Production code uses `LinuxGuestFs.deleteTree`.
- The Linux-guest host tests (`LinuxGuestInstallerTest`, `OwlLinuxGuestTest`, `OwlLinuxSourcesTest`) were removed
  after the incident: they planted links to real host paths and ran the host's bash. Do not recreate tests that
  extract real rootfs archives, link to host paths or run host shells.
- Symlink/path-traversal fixtures must point at a `TemporaryFolder` directory, never at `/`, `$HOME`
  or any real host path.
- Unit tests run sandboxed (`HOME`/`java.io.tmpdir` under `build/test-sandbox`); do not bypass it with
  hand-made `java -cp` harnesses outside Gradle.
- If files disappear unexpectedly while running anything, stop immediately and tell the user. Never
  re-run the command, and never retry it through another runner.
