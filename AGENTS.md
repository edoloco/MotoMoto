# MotoMoto — guía para IAs (y personas) que trabajan en este repositorio

Responde y comenta siempre **en español** (el dueño escribe en español, a menudo desde el teléfono).
Actualiza este archivo con cada cambio que mueva piezas.

## Qué es

Control remoto de TV por Bluetooth. El teléfono se registra como **dispositivo HID** (`BluetoothHidDevice`,
Android 9+) con tres informes: teclado, control multimedia y mouse. Guarda la TV elegida y se reconecta sola.

## Reglas que no se rompen

1. **Paquete `cl.motomoto`**: no cambiarlo (el teléfono perdería la app y la TV guardada).
2. **Java, sin AndroidX ni librerías externas.** `minSdk 28`, `targetSdk 34`, AGP 8.5.2. Pantallas armadas en código.
3. **Cada envío a `main` compila y publica** `MotoMoto.apk` en Releases (`.github/workflows/build.yml`).
   Antes de subir: `git fetch` + `rebase` sobre `main`. Cambios solo en `.md` no publican.
4. La llave `app/debug.keystore` es fija (la misma de ChronOS y DUAL Motion) para que cada versión se instale encima.
5. Textos para el usuario en español de Chile, cortos. Comentarios del código en español.

## Dos modos de conexión (⋮ › Usar Bluetooth clásico / LE; pref `modo`)

- **Bluetooth LE (por defecto, `BleHid`)**: HID sobre GATT (HOGP), como los controles de Android TV. Servidor GATT
  con Información (PnP ID), Batería y HID (info, mapa de informes = `Keys.DESCRIPTOR`, punto de control, modo de
  protocolo, 3 características Report con CCCD y Report Reference). Lo HID pide cifrado: al leerlo la TV vincula.
  Se anuncia con el UUID 0x1812 (nombre en la respuesta de búsqueda). La TV lo agrega en *Vincular accesorio*.
  Las teclas son notificaciones, de a una (`onNotificationSent`). Al desconectarse vuelve a anunciarse y pide
  `server.connect(tv, true)` para que la TV vinculada se reconecte sola. Estados `VISIBLE` (esperando que la TV
  lo vincule) y `ENLAZANDO` (conectada, falta que active avisos); `CONECTADO` al activar avisos (`onReady`).
- **Clásico (`BluetoothHidDevice`)**: lo de abajo. Con Android TV (Aiwa) + Xiaomi Android 16 la TV conectaba y
  cortaba al instante: Android TV solo acepta HID clásico de equipos que ella misma conectó, y su "Vincular
  accesorio" no muestra teléfonos. Queda para otras TV (Samsung/LG).

## Mapa del código (`app/src/main/java/cl/motomoto/`)

- `BleHid` — el modo Bluetooth LE (ver arriba). `HidService.send` lo llama en el hilo principal.

- `HidService` — servicio en primer plano (tipo `connectedDevice`). `getProfileProxy(HID_DEVICE)` →
  `registerApp` con el descriptor de `Keys` → al quedar registrado conecta a la TV guardada (prefs `tv`,
  `tvName`; si no está vinculada, `createBond` y conecta al terminar). Reintenta con espera creciente (4 s … 30 s).
  Si la TV se conecta sola (porque se agregó desde la TV), queda guardada. Sin pantalla a la vista y sin TV por
  5 min, se apaga. Escucha encendido/apagado del Bluetooth. Los informes salen en orden por el hilo `hid`
  (`key`, `media`, `tap`, `type`, `mouse`, `click`). Notificación fija con "Desconectar" (`ACTION_STOP`).
  Estados: `PREPARANDO, SIN_TV, CONECTANDO, CONECTADO, BT_APAGADO, NO_SOPORTA, OCUPADO`.
- `Keys` — descriptor HID (informe 1 teclado 8 bytes, 2 multimedia 16 bits, 3 mouse 4 bytes) y códigos.
  Texto: teclado estadounidense; tildes se quitan, ñ → n.
- `RemoteActivity` — la pantalla: encabezado (estado, toca = acción según estado; ⋮ menú), fila ⏻ ☰ ⌂ 🔇,
  zona central con 4 modos (Cruz `DPadView`, Mouse `TouchpadView`, Texto, 123), Atrás ⏯ ⏹, volumen,
  multimedia, canal. Botones: apretar = tecla abajo, soltar = arriba (mantener = la TV repite).
  Si la TV no acepta (`stuck()`: 2+ intentos o `connect` devolvió false), tocar el estado o un botón abre `repairHelp`: desvincular en los dos y vincular desde la TV con MotoMoto abierto (la TV debe ver el registro HID del teléfono). ⏻ es el vector `ic_power` (el carácter no existe en todas las fuentes).
  ⋮ › Diagnóstico: `HidService.log` (registro de 200 líneas: perfil, registro, vínculo, enlace ACL, estados HID, si `connect` fue rechazado) con Copiar. `createBond` solo cuando el usuario elige la TV en la lista (`allowBond`): si se desvincula, se espera que vincule la TV (la TV solo registra el teléfono como control si ella vincula; si vincula el teléfono, Android TV lo muestra sin "Conectar"); al quedar vinculada la TV guardada se reintenta a los 1,5 s.
  Si la TV conecta y corta en <3 s tres veces seguidas: estado `CORTA`, el teléfono deja de llamar 2 min (`passiveUntil`) para que conecte la TV (`cutHelp`); `retryNow` sale de la espera. Visto con Aiwa Android TV + Xiaomi Android 16: CONECTADO → desconectado en <1 s cuando llama el teléfono.
  Texto: manda solo la diferencia (borra y escribe lo cambiado); Enter limpia el campo.
- `TvPicker` — "Elegir mi TV": vinculados (primero los de clase audio/video), búsqueda, y hacer visible el
  teléfono con instrucciones por marca.
- `Updater` — igual que en DUAL Motion: Releases de `edoloco/MotoMoto`, descarga `MotoMoto.apk`, `PackageInstaller`.
- `Ui` — colores (fondo oscuro, acento coral `#FF6B4A`) y botones.

## Teclas

Cruz y OK = teclado (flechas, Enter). Atrás `0x224`, Inicio `0x223`, Menú `0x40`, Apagar `0x30`, volumen
`0xE9/0xEA`, silencio `0xE2`, canal `0x9C/0x9D`, multimedia `0xB3–0xB7, 0xCD` = control multimedia (consumer).
