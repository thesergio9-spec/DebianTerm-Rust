# DebianTerm — Grafo de arquitectura y revisión

- **Repositorio:** `/root/debian-termux-rs` (edición Rust-Hybrid, la activa)
- **Commit base:** `492a07e` — *Release v2.5.7-rust*; fixes en `07d73dc`, `6e1bbd3`, `78ac81f` y releases **v2.5.8-rust** / **v2.5.9-rust**
- **Fecha:** 2026-12-12
- **Tamaño:** 52 archivos Java (33.671 LOC) + 43 archivos Rust (~10,5k LOC)
- **Grafo graphify:** 3.164 nodos · 9.127 aristas · 110 comunidades · **0 ciclos de imports**
- **Frescura:** reconstruido sobre HEAD el 2026-12-12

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
  A->>S: exec debian
  S->>K: mount bind /dev, devpts, proc, sys,<br/>tmp, shm, sdcard, external_sd
  S->>K: mkdir /dev/chroot_sessions + marcador PID
  S->>D: chroot /bin/bash -l
  D-->>U: shell listo

  U->>A: Cierra terminal / app
  A--xS: cierra el PTY (SIGHUP)
  S->>S: trap EXIT -> cleanup_session
  S->>S: cleanup_orphans (mata opencode-pty del chroot)
  S->>K: umount -l de los 8 puntos
  Note over S,D: ✅ Corregido: cleanup_orphans mata el daemon<br/>huérfano antes de desmontar (por /proc/PID/root).
```

### Bug confirmado en producción y fix aplicado

En el teléfono se encontró un `opencode-pty` huérfano (PID 24216, PPID 1) con
**23 h vivo y 16 h 10 min de CPU**, girando al 100% de un núcleo, después de que
se cerrara una sesión anterior del chroot. Su runtime dir había sido borrado.

**Fix aplicado (`✅`)**: se añadió `cleanup_orphans()` a los dos generadores de
scripts:

- `ChrootManager.generateEntryScript()` (`android-app/src/com/debianchroot/term/ChrootManager.java`)
- `RootContainerManager.buildContainerEntryScript()` (`android-app/src/com/debianchroot/term/RootContainerManager.java`)

La función recorre `/proc/[0-9]*/cmdline`, comprueba que
`readlink /proc/PID/root` esté dentro de `$CHROOT` y mata únicamente procesos
`opencode-pty ... daemon` de ese chroot. Se llama al inicio de `umount_chroot()`,
antes de desmontar. No usa `pkill` (no siempre disponible en Android) y no toca
daemons de otros contenedores.

También se actualizó `VerifyAll.java` (tests 4 y 35) y se aplicó el mismo parche
al script instalado en el teléfono, con respaldo
`/data/local/bin/debian.bak-cleanup-20261212`.


---

## 5. Hallazgos de la revisión

| Prioridad | Hallazgo | Evidencia | Estado |
|---|---|---|---|
| **P1** | Fuga de procesos al cerrar el chroot | `ChrootManager` / `RootContainerManager`; caso real PID 24216 | **✅ Corregido**: `cleanup_orphans()` + tests |
| **P2** | `MainActivity` es un monolito | 8.533 LOC; nodo dios con 255 aristas | **Pendiente**: extraer controladores |
| **P3** | Ciclos de imports en `rfb` | 4 ciclos: `mod ↔ session ↔ protocol ↔ handshake` | **✅ Corregido**: nuevo `rfb/types.rs`; 0 ciclos |
| **P4** | Doble implementación Java + Rust | `SixelDecoder`, `TarExtractor`, `RfbClient`, `TerminalEmulator` | **Aceptado**: harness de paridad en CI |
| **P5** | `targetSdk=28` | `AndroidManifest.xml` | **📄 Documentado** abajo |
| **P6** | Cobertura incompleta del grafo | 29 archivos sin clasificar: 12 `.so`, 10 `.xml`, 3 sin extensión | **Parcial**: nodos externos en el grafo curado |
| **P7** | Valores por defecto que calientan el equipo | `auto_wakelock=true`, `auto_enter_terminal=true` | **Pendiente**: opt-in / aviso en UI |
| **P8** | Spin del daemon PTY **activo** (upstream) | `opencode-pty 0.6.0` (PID 7663 al 99%; el shell de la sesión dejó de responder) | **Mitigado**: reiniciar OpenCode; actualizar upstream |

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
| `cleanup_orphans()` en `ChrootManager` y `RootContainerManager` | `javac` OK · `sh -n` OK · tests 4 y 35 de `VerifyAll` OK |
| `rfb/types.rs` + imports actualizados | `cargo test --workspace --all-targets` OK · `cargo clippy --workspace --all-targets -- -D warnings` OK |
| Script instalado en el teléfono | Parcheado con respaldo · `sh -n` OK |
| Grafo graphify regenerado | 3.162 nodos · 9.124 aristas · **0 ciclos de imports** |


### Estado del grafo graphify

- 3.164 nodos · 9.127 aristas · 110 comunidades (46 mostradas).
- 87% aristas EXTRACTED · 13% INFERRED (confianza media 0.85).
- **0 ciclos de imports** (antes había 4 en `rfb`).
- Nodos dios: `MainActivity` (255), `TerminalEmulator` (139), `LorieView` (108),
  `TerminalView` (104), `TerminalSettings` (104), `TerminalSession` (96),
  `DebianTermService` (81), `CoreError` (62), `VerifyAll` (59), `RfbClient` (56).
- Artefactos: `graphify-out/graph.json`, `graph.html`, `GRAPH_REPORT.md`,
  `manifest.json` (actualizados el 2026-12-12).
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
