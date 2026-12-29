# DebianTerm — Grafo de arquitectura y revisión

- **Repositorio:** `/root/debian-termux-rs` (edición Rust-Hybrid, la activa)
- **Commit base:** `v2.5.12-rust` (`versionCode 25`) — detección root/chroot rápida en una sola pasada (`ls -ld /proc/[0-9]*/root`, `du -shx`, timeouts acotados en `settings`/`device_config`, aceptación parcial `__DT_ROOT_OK__`, TTL negativo de 3 s y diagnósticos de fallo `su`) + endurecimiento de ciclo de vida chroot/namespaces/sesiones root (2026-12-29)
- **Fecha:** 2026-12-13
- **Tamaño:** 52 archivos Java (~34,8k LOC) + 43 archivos Rust (~10,5k LOC)
- **Grafo graphify:** 3.185 nodos · 9.207 aristas · 114 comunidades · **0 ciclos de imports**
- **Frescura:** reconstruido con `graphify update .` el 2026-12-13

---

## 1. Grafo de arquitectura (componentes)

```mermaid
flowchart TB

  subgraph UI["Android · UI"]
    MA["MainActivity<br/>8.533 LOC · 255 aristas"]
    TV["TerminalView<br/>+ TerminalRenderer"]
    LORIE["LorieView<br/>X11"]
    VNC["VncCanvasView"]
    EKB["ExtraKeysBarView"]
    DRAWER["SlideDrawerLayout"]
    I18N["AppI18n"]
  end

  subgraph SVC["Android · Servicio y sesiones"]
    DTS["DebianTermService<br/>Foreground Service"]
    TS["TerminalSession"]
    TSET["TerminalSettings"]
    BOOT["BootReceiver"]
    PHANTOM["PhantomProcessManager"]
  end

  subgraph DEB["Gestión de espacios Debian"]
    INST["ChrootInstaller"]
    CM["ChrootManager<br/>genera entry script + execSu"]
    RCM["RootContainerManager"]
    PM["ProotManager"]
    PSM["ProotSpaceManager"]
    DM["DesktopManager"]
    UPG["DebianUpgradeManager"]
    BAK["BackupManager"]
    DOCS["DebianDocumentsProvider"]
    SYS["SystemRequirements"]
  end

  subgraph BR["Puente JNI"]
    RB["RustBridge"]
    RTE["RustTerminalEmulator"]
    JNI["debianterm-jni<br/>libdebianterm_core.so"]
  end

  subgraph RS["Rust core (safe)"]
    CORE["debianterm-core"]
    SIX["sixel"]
    TAR["tar"]
    RFB["rfb"]
    TERM["terminal"]
    PTY["debianterm-pty"]
    CLI["debianterm-cli"]
  end

  subgraph HOST["Sistema"]
    CHROOT["Debian chroot<br/>/data/local/debian"]
    PROOT["PRoot rootfs"]
    X11["Servidor X11 / VNC"]
    ART["Android / ART"]
  end

  MA --> TV
  MA --> LORIE
  MA --> VNC
  MA --> EKB
  MA --> DRAWER
  MA --> TSET
  MA --> SYS
  MA --> INST
  MA --> DM
  MA --> UPG
  MA --> BAK
  MA --> DTS

  DTS --> TS
  DTS --> CM
  DTS --> PM
  TS --> RB
  TS --> TSET
  TS --> TV

  INST --> CM
  INST --> RCM
  INST --> PM
  RCM --> CM
  PSM --> PM
  DM --> CM
  DM --> PM
  DM --> LORIE
  DM --> VNC
  UPG --> CM
  BAK --> TAR
  DOCS --> CM
  BOOT --> DTS
  PHANTOM --> TS

  TV --> RTE
  RTE --> RB
  TS --> RB
  RB --> JNI
  JNI --> CORE
  JNI --> PTY
  CORE --> SIX
  CORE --> TAR
  CORE --> RFB
  CORE --> TERM
  CLI --> CORE

  CM --> CHROOT
  PM --> PROOT
  DM --> X11
  DTS --> ART

  classDef hot fill:#7f1d1d,stroke:#ef4444,color:#fff;
  class CM,RCM hot;
```

> Los nodos en rojo son los que participan en el ciclo de vida del chroot y en el
> bug de procesos huérfanos descrito en la sección 4.

---

## 2. Grafo de crates y módulos Rust

```mermaid
flowchart LR

  CLI["debianterm-cli<br/>parity + bench"]
  JNI["debianterm-jni<br/>cdylib · 44 exports"]
  PTY["debianterm-pty<br/>/dev/ptmx · fork/execve"]

  subgraph COREBOX["debianterm-core · forbid unsafe"]
    SIX["sixel<br/>decoder · palette"]
    TAR["tar<br/>header · security"]
    RFB["rfb<br/>handshake · protocol · framebuffer · session"]
    TYPES["types<br/>constantes · RfbEvent · RfbSessionInfo"]
    TERM["terminal<br/>emulator · buffer · search · wcwidth · key_handler · colors · style"]
    ERR["error<br/>CoreError"]
  end

  JNI --> CORE
  JNI --> PTY
  CLI --> CORE

  CORE --> SIX
  CORE --> TAR
  CORE --> RFB
  CORE --> TERM
  CORE --> ERR
  RFB --> TYPES
```

Estructura de `terminal/` (18 módulos, todos ≤ 400 LOC):

```text
terminal/
├── mod.rs
├── emulator/   mod · stream · emit · ops · csi · dec_csi · sgr_osc_dcs · viewport
├── buffer.rs · buffer_resize.rs · row.rs · search.rs
├── wcwidth.rs · colors.rs · style.rs · key_handler.rs · byte_queue.rs
```

---

## 3. Flujo de datos de una sesión de terminal

```mermaid
sequenceDiagram
  autonumber
  participant KB as Teclado / IME
  participant TV as TerminalView
  participant TS as TerminalSession
  participant PTY as debianterm-pty
  participant EM as Emulator Rust o Java
  participant TR as TerminalRenderer

  KB->>TV: KeyEvent
  TV->>TS: write(bytes)
  TS->>PTY: write(/dev/ptmx)
  PTY-->>TS: read(bytes del proceso)
  TS->>EM: append(bytes)
  EM-->>TS: respuesta DA/DSR + estado
  TS-->>TV: snapshot de filas y estilos
  TV->>TR: draw
  TR-->>KB: pantalla actualizada
```

La ruta Rust se usa cuando `RustBridge.ensureLoaded()` devuelve `true`; si el
`.so` no está disponible, cada hot path cae a la implementación Java
(`TerminalEmulator`, `SixelDecoder`, `TarExtractor`, `RfbClient`).

---

## 4. Ciclo de vida del chroot (inicio / cierre)

```mermaid
sequenceDiagram
  autonumber
  participant U as Usuario
  participant A as DebianTerm
  participant S as Entry script debian
  participant K as Kernel Android
  participant D as Debian chroot

  U->>A: Abre terminal / espacio
  A->>S: exec su -mm -c debian (namespace global)
  S->>K: is_mounted (/proc/mounts) + mount bind /dev, devpts, proc, sys, tmp, shm, sdcard, external_sd
  S->>S: register_session (PID + starttime) + DEBIANTERM_SESSION_ID
  S->>D: chroot setsid -w -c /bin/bash -l
  D-->>U: shell listo

  U->>A: Cierra terminal / app
  A->>S: finishGracefully (SIGHUP/SIGTERM + fallback su tree si EPERM en KSU)
  S->>S: trap cleanup_session (trap '' HUP INT TERM)
  S->>S: cleanup_session_procs (reap efímeros del SESSION_ID, respeta keepalive)
  S->>S: si 0 sesiones vivas -> cleanup_orphans (opencode-pty/opencode+hijos/sesiones muertas/zombis 0-mount)
  S->>K: si 0 procesos en CHROOT (o stop/umount) -> umount limpio (sin romper daemons persistentes)
  Note over S,D: ✅ Endurecido: namespace único (-mm), cierre real UID 0,<br/>limpieza en 3 niveles y guarda anti-zombi antes de desmontar.
```

### Bugs confirmados en producción y endurecimiento aplicado

1. **Huérfano `opencode-pty` al 100% CPU (v2.5.8/v2.5.9) + `opencode serve` / MCP duplicados / namespaces zombi (endurecimiento integral):**
   - Inicialmente se detectó `opencode-pty` (PID 24216) quemando 1 núcleo 23 h, y posteriormente se comprobó que `cleanup_orphans()` limitado a `opencode-pty` dejaba sobrevivir `opencode serve --service`, hijos duplicados (`rea mcp`) y 4 mount namespaces fragmentados con procesos en estado zombi (`0 mounts`).
   - Además, `TerminalSession.finishGracefully()` fallaba silenciosamente con `EPERM` en KernelSU/APatch (app UID vs `su` UID 0), `is_mounted()` tenía falsos positivos leyendo `/proc/1/mountinfo`, y el análisis con `graphify callers "execWithBinary"` destapó 6 invocaciones de `su` sin `-mm` (incluido el probe gráfico de contenedores `.img` en `MainActivity`, `DesktopManager`, `BackupManager`, `DebianUpgradeManager`, `ChrootInstaller` y `DebianTermService`).

**Fix integral aplicado (`✅`)**:

- **Namespace global unificado (`su -mm`):** cacheado en `ChrootManager.inspectStatusCached()` sin prompts extra y aplicado vía `buildSuShellCommand(...)` / `mountMaster=true` en `DebianTermService`, `ChrootInstaller`, `RootContainerManager`, `DesktopManager`, `BackupManager`, `DebianUpgradeManager` y `MainActivity`.
- **Cierre real de sesiones root UID 0:** `TerminalSession.wasSignalPermissionDenied()` + `closeTerminalFdOnce()` coordinados con `ChrootManager.buildTerminateRootPidsCommand(...)` desde `DebianTermService` (`removeSessionInternal`, `stopAllSessionsAndSelf`, `onDestroy`).
- **Helpers compartidos de ciclo de vida (`ChrootManager.buildChrootProcessHelpersSnippet()`):** reutilizados por `ChrootManager`, `RootContainerManager`, `unmountChroot` y `buildUnmountContainerCommand`:
  - `is_mounted()` sobre `/proc/mounts` del namespace actual + fallback `/data/media/0` para `/sdcard`.
  - Marcadores inmunes a reciclaje de PID (`/proc/PID/stat` starttime) y etiquetado `DEBIANTERM_SESSION_ID` + registro de sesión en `exec)`.
  - Limpieza en 3 niveles: `cleanup_session_procs` (por sesión), `cleanup_orphans` (huérfanos `opencode-pty`/`opencode` + árboles hijos, sesiones muertas y zombis sin `$CHROOT/proc`, preservando `DEBIANTERM_KEEP_ALIVE=1` y daemons persistentes), y `stop_all_chroot_procs` (`stop|umount` / botón desmontar).
  - Guarda de desmontaje automático: en cierre de última pestaña solo desmonta si `count_chroot_procs == 0` (salvo `DEBIANTERM_KILL_ALL_ON_EXIT=1`) para nunca arrancar `/proc`/`/dev` bajo daemons vivos.
  - Subcomandos `cleanup` y `procs`, métricas `PROCS`/`ORPHANS`/`MNT_NS` en `ChrootStatus`, y botón **Limpiar procesos huérfanos** en UI.
  - Cobertura end-to-end con subprocesos reales en `VerifyAll` (Test 40; **40/40 PASS**).


---

## 5. Hallazgos de la revisión

| Prioridad | Hallazgo | Evidencia | Estado |
|---|---|---|---|
| **P1** | Fuga de procesos y namespaces zombi al cerrar el chroot | `ChrootManager` / `RootContainerManager`; PID 24216 + `opencode serve` / `rea mcp` duplicados | **✅ Endurecido**: limpieza en 3 niveles, `DEBIANTERM_SESSION_ID`, guarda anti-zombi y tests |
| **P2** | `MainActivity` es un monolito | ~8.580 LOC; nodo dios con 255 aristas | **Pendiente**: extraer controladores |
| **P3** | Ciclos de imports en `rfb` | 4 ciclos: `mod ↔ session ↔ protocol ↔ handshake` | **✅ Corregido**: nuevo `rfb/types.rs`; 0 ciclos |
| **P4** | Doble implementación Java + Rust | `SixelDecoder`, `TarExtractor`, `RfbClient`, `TerminalEmulator` | **Aceptado**: harness de paridad en CI |
| **P5** | `targetSdk=28` | `AndroidManifest.xml` | **📄 Documentado** abajo |
| **P6** | Cobertura incompleta del grafo | 29 archivos sin clasificar: 12 `.so`, 10 `.xml`, 3 sin extensión | **Parcial**: nodos externos en el grafo curado |
| **P7** | Valores por defecto que calientan el equipo | `auto_wakelock=false` y `auto_enter_terminal=false` en `TerminalSettings` (solo activos si el usuario los enciende) | **Verificado**: opt-in en código |
| **P8** | Spin del daemon PTY **activo** (upstream) | `opencode-pty 0.6.0` (PID 7663 al 99%; el shell de la sesión dejó de responder) | **Mitigado**: reiniciar OpenCode + botón limpieza huérfanos en UI |
| **P9** | Cierre fallido UID 0 (`EPERM` en KSU) y fragmentación de mount namespaces sin `-mm` | `TerminalSession`, `DebianTermService` y 6 callers de `execWithBinary`/`execSu` detectados con `graphify callers` | **✅ Corregido**: `-mm` unificado en toda la app + terminación root por árbol de procesos |

### P8 — spin del daemon PTY activo

Además del huérfano, se observó que un `opencode-pty` **activo** también puede
entrar en bucle al 100%: el shell de la sesión empieza a dar timeout y la CPU
sube. Matar ese daemon hace que OpenCode arranque uno nuevo sano
(PID 18835, 0,3% CPU). Es un bug de `opencode-pty 0.6.0`; la mitigación inmediata
es reiniciar OpenCode, y la definitiva actualizar esa dependencia.


### Nota sobre `targetSdk=28`

DebianTerm se distribuye por GitHub Releases, no por Play Store. `targetSdk=28`
se mantiene por compatibilidad con `exec`, `chroot`, el servicio en primer plano
y el acceso legacy a almacenamiento. Si en el futuro se publica en Play, habrá
que subir a `targetSdk` 35+ y revisar `FOREGROUND_SERVICE`, `MANAGE_EXTERNAL_STORAGE`
y las restricciones de procesos en segundo plano de Android 14/15.

### Cambios aplicados y validación

| Cambio | Validación |
|---|---|
| Endurecimiento ciclo de vida chroot/namespaces/sesiones root + UI | `preflight.sh` OK · `VerifyAll` **40/40 PASS** (incluye Test 40 con subprocesos reales) |
| `rfb/types.rs` + imports actualizados | `cargo test --workspace --all-targets` OK · `cargo clippy --workspace --all-targets -- -D warnings` OK |
| Grafo graphify regenerado | **3.185 nodos · 9.207 aristas · 114 comunidades · 0 ciclos de imports** |


### Estado del grafo graphify

- **3.185 nodos · 9.207 aristas · 114 comunidades** (49 mostradas, 65 delgadas omitidas).
- 87% aristas EXTRACTED · 13% INFERRED (confianza media 0.85) · 0% AMBIGUOUS.
- **0 ciclos de imports** (antes había 4 en `rfb`).
- Nodos dios: `MainActivity` (255), `TerminalEmulator` (147), `LorieView` (108),
  `TerminalView` (101), `TerminalSettings` (95), `DebianTermService` (83),
  `CoreError` (62), `VerifyAll` (61), `RfbClient` (56), `TerminalSession` (55).
- Artefactos: `graphify-out/graph.json`, `graph.html`, `GRAPH_REPORT.md`,
  `manifest.json` (actualizados el 2026-12-13).
- `graphify-out/` y `.agents/` están **sin trackear** en git (`??`).

### Lo que está bien

- Rust core modular: ningún archivo de `debianterm-core` supera 400 LOC.
- `#![forbid(unsafe_code)]` en los crates seguros; `unsafe` confinado a PTY/JNI.
- 31 `#[test]` nativos + doctests + proptest + harness de paridad diferencial.
- Paridad Java↔Rust verificada con `MAX_ABS_ERROR=0` en 50 seeds.
- Separación clara: Java para UI/servicios/SAF, Rust para cómputo/protocolos/PTY.

---

## 6. Cómo regenerar / consultar el grafo

```bash
# Re-extraer código (sin coste de LLM)
graphify update .

# Renombrar comunidades (requiere backend LLM configurado)
graphify cluster-only .

# Consultas puntuales
graphify explain "ChrootManager"
graphify path "MainActivity" "debianterm-core"
graphify section "docs/BLUEPRINT.md#2. Target Safe Rust Architecture & Module Graph"
```

Abrir `graphify-out/graph.html` en el navegador para el grafo interactivo
completo (3.147 nodos).
