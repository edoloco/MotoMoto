package cl.motomoto;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import java.util.concurrent.Executor;

/**
 * El corazón de MotoMoto: un servicio en primer plano que registra el teléfono como teclado/control/mouse
 * Bluetooth (BluetoothHidDevice, Android 9+), recuerda la TV elegida y se vuelve a conectar sola a ella:
 * al abrir la app, al encender el Bluetooth y cada vez que la conexión se corta.
 *
 * Todo el estado vive en el hilo principal; los informes a la TV salen en orden por un hilo propio ("hid").
 */
@SuppressLint("MissingPermission") // la pantalla pide los permisos antes de arrancar el servicio
public final class HidService extends Service {

    // ---------------------------------------------------------------- estados
    static final int PREPARANDO = 0, SIN_TV = 1, CONECTANDO = 2, CONECTADO = 3, BT_APAGADO = 4, NO_SOPORTA = 5, OCUPADO = 6,
            CORTA = 7, // la TV acepta y corta al instante: se espera a que ella se conecte
            VISIBLE = 8,  // BLE: anunciándose, esperando que la TV lo vincule
            ENLAZANDO = 9; // BLE: la TV se conectó y está terminando de vincular

    interface Listener { void onState(); }

    private static HidService me;
    private static Listener listener;
    private static boolean uiVisible;
    private static long hiddenAt;

    static final String ACTION_STOP = "cl.motomoto.STOP";
    private static final String CANAL = "conexion";
    private static final int NOTI = 1;
    /** Sin la pantalla abierta y sin TV, el servicio se apaga solo después de esto. */
    private static final long APAGAR_SIN_TV_MS = 5 * 60_000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread hilo;
    private Handler hidH;

    private BluetoothAdapter adapter;
    private BluetoothHidDevice hid;
    private BluetoothDevice host;      // la TV conectada ahora
    private boolean registered, closing, receivers;
    private int state = PREPARANDO, attempts;
    private boolean refused; // la última vez Android ni siquiera intentó conectar
    private long connectedAt; // cuándo se conectó (para ver si la TV corta al instante)
    private int flaps;        // conexiones cortadas al instante seguidas
    private long passiveUntil; // hasta entonces el teléfono no llama: espera que la TV se conecte
    private static final long PASIVO_MS = 120_000L;
    private long lostAt;
    private BluetoothDevice pendingBond;
    private boolean allowBond;
    private BleHid ble; // modo Bluetooth LE (el de los controles de Android TV)

    /** Modo de conexión: "ble" (por defecto) o "clasico". */
    static boolean bleMode(Context c) { return !"clasico".equals(prefs(c).getString("modo", "ble")); }

    boolean usingBle() { return ble != null; } // solo se vincula desde el teléfono si el usuario eligió la TV en la lista

    // ---------------------------------------------------------------- registro de diagnóstico
    private static final java.util.ArrayDeque<String> LOG = new java.util.ArrayDeque<>();

    /** Anota un paso de la conexión (se ve en ⋮ › Diagnóstico). */
    static synchronized void log(String msg) {
        String t = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date());
        LOG.addLast(t + "  " + msg);
        while (LOG.size() > 200) LOG.removeFirst();
    }

    static synchronized String logText() {
        StringBuilder b = new StringBuilder();
        b.append("Teléfono: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" · Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n\n");
        for (String l : LOG) b.append(l).append('\n');
        return b.toString();
    }

    private static String bondName(int b) {
        return b == BluetoothDevice.BOND_BONDED ? "vinculada" : b == BluetoothDevice.BOND_BONDING ? "vinculando" : "sin vincular";
    }

    private static String stName(int st) {
        switch (st) {
            case BluetoothProfile.STATE_CONNECTED: return "CONECTADO";
            case BluetoothProfile.STATE_CONNECTING: return "conectando";
            case BluetoothProfile.STATE_DISCONNECTING: return "desconectando";
            case BluetoothProfile.STATE_DISCONNECTED: return "desconectado";
            default: return "estado " + st;
        }
    }

    // ---------------------------------------------------------------- acceso desde la pantalla
    static void start(Context c) {
        Intent i = new Intent(c, HidService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    static HidService get() { return me; }

    static void setListener(Listener l) { listener = l; }

    /** La pantalla está a la vista: si estaba esperando, se reintenta conectar de inmediato. */
    static void setUiVisible(boolean v) {
        uiVisible = v;
        if (!v) hiddenAt = SystemClock.elapsedRealtime();
        HidService s = me;
        if (v && s != null && s.host == null && (s.registered || s.ble != null)) { s.attempts = 0; s.connectSaved(); }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("motomoto", MODE_PRIVATE); }

    static String savedTv(Context c) { return prefs(c).getString("tv", null); }

    static String savedTvName(Context c) {
        String n = prefs(c).getString("tvName", null);
        return n != null && !n.isEmpty() ? n : "la TV";
    }

    int state() { return state; }

    /** Varios intentos sin respuesta: casi siempre la TV no tiene al teléfono vinculado como control. */
    boolean stuck() { return ble == null && (state == CORTA || (state == CONECTANDO && (attempts >= 2 || refused))); }

    /** Volver a intentar desde el teléfono (sale de la espera). */
    void retryNow() {
        flaps = 0;
        passiveUntil = 0;
        attempts = 0;
        log("Reintento pedido a mano");
        connectSaved();
    }

    boolean connected() { return host != null && state == CONECTADO; }

    /** Texto de una línea para el encabezado. */
    String stateText() {
        switch (state) {
            case CONECTADO: return "Conectado a " + nameOf(host);
            case CONECTANDO: if (ble != null) return "Esperando a " + savedTvName(this) + "… (¿está encendida?)";
                return stuck() ? savedTvName(this) + " no acepta la conexión · toca aquí" : "Conectando a " + savedTvName(this) + "…";
            case SIN_TV: return "Sin TV elegida · toca aquí para vincular";
            case CORTA: return savedTvName(this) + " corta la conexión · toca aquí";
            case VISIBLE: return "Listo · en la TV: Vincular accesorio (toca aquí)";
            case ENLAZANDO: return nameOf(host) + " conectada · terminando de vincular…";
            case BT_APAGADO: return "Bluetooth apagado · toca para encenderlo";
            case NO_SOPORTA: return "Este teléfono no puede funcionar como control Bluetooth";
            case OCUPADO: return "Otra app está usando el modo teclado Bluetooth";
            default: return "Preparando…";
        }
    }

    // ---------------------------------------------------------------- ciclo de vida
    @Override public void onCreate() {
        super.onCreate();
        me = this;
        hilo = new HandlerThread("hid");
        hilo.start();
        hidH = new Handler(hilo.getLooper());
        goForeground();
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        registerReceiver(btReceiver, f);
        receivers = true;
        init();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            shutdown();
            return START_NOT_STICKY;
        }
        goForeground();
        if (host == null && (registered || ble != null)) { attempts = 0; connectSaved(); }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        closing = true;
        main.removeCallbacksAndMessages(null);
        if (receivers) { try { unregisterReceiver(btReceiver); } catch (Exception ignored) { } receivers = false; }
        releaseHid();
        if (hilo != null) hilo.quitSafely();
        if (me == this) me = null;
        notifyUi();
        super.onDestroy();
    }

    /** "Desconectar" (pantalla o notificación): suelta la TV y apaga el servicio. */
    void shutdown() {
        closing = true;
        releaseHid();
        stopForeground(true);
        stopSelf();
        notifyUi();
    }

    // ---------------------------------------------------------------- Bluetooth
    private void init() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
        if (adapter == null) { setState(NO_SOPORTA); return; }
        if (!adapter.isEnabled()) { setState(BT_APAGADO); return; }
        setState(PREPARANDO);
        if (bleMode(this)) {
            BleHid b = new BleHid(this, bleEvents);
            if (b.supported()) {
                log("Modo Bluetooth LE (como los controles de Android TV)");
                ble = b;
                ble.start();
                BluetoothDevice tv = savedDevice();
                boolean known = tv != null && tv.getBondState() == BluetoothDevice.BOND_BONDED;
                setState(known ? CONECTANDO : VISIBLE);
                if (known) ble.connectBack(tv);
                scheduleRetry();
                return;
            }
            log("Este teléfono no puede anunciarse por Bluetooth LE: uso el modo clásico");
        }
        boolean ok;
        try {
            ok = adapter.getProfileProxy(this, profileListener, BluetoothProfile.HID_DEVICE);
        } catch (Exception e) { ok = false; log("getProfileProxy falló: " + e); }
        log("Pedir perfil HID: " + (ok ? "ok" : "NO DISPONIBLE"));
        if (!ok) setState(NO_SOPORTA);
    }

    private final BluetoothProfile.ServiceListener profileListener = new BluetoothProfile.ServiceListener() {
        @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (profile != BluetoothProfile.HID_DEVICE) return;
            if (closing) { try { adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy); } catch (Exception ignored) { } return; }
            hid = (BluetoothHidDevice) proxy;
            log("Perfil HID listo");
            register();
        }

        @Override public void onServiceDisconnected(int profile) {
            if (profile != BluetoothProfile.HID_DEVICE) return;
            hid = null;
            registered = false;
            host = null;
            log("Perfil HID perdido");
            if (!closing) setState(adapter != null && adapter.isEnabled() ? PREPARANDO : BT_APAGADO);
        }
    };

    private void register() {
        if (hid == null) return;
        BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(
                "MotoMoto", "Control remoto MotoMoto", "edoloco", BluetoothHidDevice.SUBCLASS1_COMBO, Keys.DESCRIPTOR);
        Executor ex = main::post;
        boolean ok;
        try { ok = hid.registerApp(sdp, null, null, ex, callback); } catch (Exception e) { ok = false; log("registerApp falló: " + e); }
        log("Registrar como control: " + (ok ? "pedido" : "RECHAZADO"));
        if (!ok) setState(OCUPADO);
    }

    private final BluetoothHidDevice.Callback callback = new BluetoothHidDevice.Callback() {
        @Override public void onAppStatusChanged(BluetoothDevice plugged, boolean reg) {
            registered = reg;
            log("Registro: " + (reg ? "activo" : "INACTIVO") + (plugged != null ? " · equipo " + nameOf(plugged) : ""));
            if (closing) return;
            if (!reg) { host = null; setState(OCUPADO); return; }
            attempts = 0;
            connectSaved();
        }

        @Override public void onConnectionStateChanged(BluetoothDevice device, int st) {
            if (closing || device == null) return;
            log("HID " + nameOf(device) + ": " + stName(st));
            if (st == BluetoothProfile.STATE_CONNECTED) {
                host = device;
                connectedAt = SystemClock.elapsedRealtime();
                refused = false;
                main.removeCallbacks(retry);
                // la TV que se conecta queda guardada: la próxima vez se busca a ella
                prefs(HidService.this).edit().putString("tv", device.getAddress()).putString("tvName", nameOf(device)).apply();
                setState(CONECTADO);
            } else if (st == BluetoothProfile.STATE_CONNECTING) {
                if (host == null) setState(CONECTANDO);
            } else if (st == BluetoothProfile.STATE_DISCONNECTED) {
                if (host != null && !device.equals(host)) return; // otro equipo que no es la TV
                long now = SystemClock.elapsedRealtime();
                if (host != null) {
                    lostAt = now;
                    if (now - connectedAt < 3000) flaps++; else { flaps = 0; attempts = 0; }
                }
                host = null;
                if (flaps >= 3) {
                    // la TV no acepta que el teléfono la llame: dejar de insistir y esperar que ella se conecte
                    passiveUntil = now + PASIVO_MS;
                    flaps = 0;
                    log("La TV corta al instante. Dejo de llamar 2 min: conecta el teléfono desde la TV");
                    main.removeCallbacks(retry);
                    setState(CORTA);
                    main.postDelayed(retry, PASIVO_MS);
                    return;
                }
                scheduleRetry();
            }
        }

        @Override public void onGetReport(BluetoothDevice device, byte type, byte id, int bufferSize) {
            log("TV pide informe " + id + " tipo " + type);
            if (hid == null) return;
            int len = id == Keys.ID_TECLADO ? 8 : id == Keys.ID_MEDIA ? 2 : id == Keys.ID_MOUSE ? 4 : -1;
            try {
                if (len < 0) hid.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID);
                else hid.replyReport(device, type, id, new byte[len]);
            } catch (Exception ignored) { }
        }

        @Override public void onSetProtocol(BluetoothDevice device, byte protocol) {
            log("TV pide protocolo " + (protocol == 0 ? "arranque (boot)" : "informes"));
        }

        @Override public void onVirtualCableUnplug(BluetoothDevice device) {
            log("La TV DESENCHUFÓ el cable virtual (quitó el vínculo HID)");
        }

        @Override public void onInterruptData(BluetoothDevice device, byte id, byte[] data) {
            log("TV manda datos al informe " + id);
        }

        @Override public void onSetReport(BluetoothDevice device, byte type, byte id, byte[] data) {
            log("TV fija informe " + id + " (" + (data != null ? data.length : 0) + " bytes)");
            if (hid == null) return;
            try { hid.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS); } catch (Exception ignored) { }
        }
    };

    private BluetoothDevice savedDevice() {
        String a = savedTv(this);
        if (a == null || adapter == null) return null;
        try { return adapter.getRemoteDevice(a); } catch (Exception e) { return null; }
    }

    private final BleHid.Events bleEvents = new BleHid.Events() {
        @Override public void onConnected(BluetoothDevice d) {
            if (closing) return;
            host = d;
            connectedAt = SystemClock.elapsedRealtime();
            main.removeCallbacks(retry);
            setState(ENLAZANDO);
        }

        @Override public void onReady(BluetoothDevice d) {
            if (closing) return;
            host = d;
            attempts = 0;
            main.removeCallbacks(retry);
            prefs(HidService.this).edit().putString("tv", d.getAddress()).putString("tvName", nameOf(d)).apply();
            setState(CONECTADO);
        }

        @Override public void onDisconnected(BluetoothDevice d) {
            if (closing) return;
            host = null;
            lostAt = SystemClock.elapsedRealtime();
            BluetoothDevice tv = savedDevice();
            setState(tv != null && tv.getBondState() == BluetoothDevice.BOND_BONDED ? CONECTANDO : VISIBLE);
            scheduleRetry();
        }

        @Override public void onAdvertising(boolean on, String error) {
            if (!on && host == null) log("BLE: sin anuncio (" + error + ")");
        }
    };

    /** Conecta a la TV guardada (si no hay, queda esperando que se elija una o que la TV se conecte). */
    void connectSaved() {
        if (ble != null) {
            if (host != null || closing) return;
            ble.startAdvertising();
            BluetoothDevice tv = savedDevice();
            boolean known = tv != null && tv.getBondState() == BluetoothDevice.BOND_BONDED;
            if (known) ble.connectBack(tv);
            setState(known ? CONECTANDO : VISIBLE);
            scheduleRetry();
            return;
        }
        if (hid == null || !registered || host != null || closing) return;
        if (SystemClock.elapsedRealtime() < passiveUntil) { setState(CORTA); return; }
        String addr = savedTv(this);
        if (addr == null) { setState(SIN_TV); return; }
        BluetoothDevice d;
        try { d = adapter.getRemoteDevice(addr); } catch (Exception e) { setState(SIN_TV); return; }
        setState(CONECTANDO);
        try {
            int bond = d.getBondState();
            if (bond == BluetoothDevice.BOND_NONE) {
                // sin vínculo: solo se pide si el usuario eligió la TV en la lista. Si no, se espera a que la TV
                // vincule al teléfono (así la TV lo registra como control; si vincula el teléfono, la TV lo ve como un equipo cualquiera)
                if (!allowBond) log(nameOf(d) + " sin vincular: esperando que la TV vincule el teléfono (Vincular accesorio)");
                else if (!d.equals(pendingBond)) {
                    allowBond = false;
                    pendingBond = d;
                    boolean b = d.createBond(); // Android muestra el código; al terminar se conecta (btReceiver)
                    log("Vincular con " + nameOf(d) + ": " + (b ? "pedido" : "no se pudo"));
                } else log(nameOf(d) + " sigue sin vincular (vincúlala desde la TV o desde aquí)");
            } else if (bond == BluetoothDevice.BOND_BONDED) {
                refused = !hid.connect(d);
                log("Conectar a " + nameOf(d) + " (" + bondName(bond) + "): " + (refused ? "Android lo RECHAZÓ" : "pedido"));
            }
        } catch (Exception ignored) { }
        scheduleRetry();
    }

    /** Reintento con espera creciente: 4 s, 8 s, 12 s… hasta 30 s. */
    private void scheduleRetry() {
        main.removeCallbacks(retry);
        if (closing) return;
        if (host == null && savedTv(this) != null && state != CORTA && ble == null) setState(CONECTANDO);
        long wait = Math.min(4000L * (attempts + 1), 30_000L);
        main.postDelayed(retry, wait);
    }

    private final Runnable retry = new Runnable() {
        @Override public void run() {
            if (closing || host != null) return;
            if (SystemClock.elapsedRealtime() < passiveUntil) return;
            // sin pantalla y sin TV por un buen rato: no gastar batería
            if (!uiVisible && SystemClock.elapsedRealtime() - Math.max(lostAt, hiddenAt) > APAGAR_SIN_TV_MS) { shutdown(); return; }
            attempts++;
            if (registered || ble != null) connectSaved(); else scheduleRetry();
        }
    };

    /** El usuario eligió una TV de la lista. */
    void pick(BluetoothDevice d) {
        if (d == null) return;
        prefs(this).edit().putString("tv", d.getAddress()).putString("tvName", nameOf(d)).apply();
        allowBond = true;
        pendingBond = null;
        if (host != null && !host.equals(d) && hid != null) { try { hid.disconnect(host); } catch (Exception ignored) { } host = null; }
        attempts = 0;
        if (host == null) connectSaved();
        notifyUi();
    }

    /** Olvidar la TV: se desconecta y no se vuelve a buscar. */
    void forget() {
        prefs(this).edit().remove("tv").remove("tvName").apply();
        main.removeCallbacks(retry);
        if (ble != null) { setState(VISIBLE); return; }
        if (host != null && hid != null) { try { hid.disconnect(host); } catch (Exception ignored) { } }
        host = null;
        setState(registered ? SIN_TV : state);
    }

    private void releaseHid() {
        main.removeCallbacks(retry);
        if (ble != null) { ble.stop(); ble = null; }
        BluetoothHidDevice h = hid;
        hid = null;
        if (h != null) {
            try { if (host != null) h.disconnect(host); } catch (Exception ignored) { }
            try { h.unregisterApp(); } catch (Exception ignored) { }
            try { if (adapter != null) adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, h); } catch (Exception ignored) { }
        }
        host = null;
        registered = false;
    }

    private final BroadcastReceiver btReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(a)) {
                int st = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                if (st == BluetoothAdapter.STATE_ON) { log("Bluetooth encendido"); if (hid == null && !closing) init(); }
                else if (st == BluetoothAdapter.STATE_TURNING_OFF || st == BluetoothAdapter.STATE_OFF) {
                    releaseHid();
                    if (!closing) setState(BT_APAGADO);
                }
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(a) || BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(a)) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                log("Enlace Bluetooth con " + nameOf(d) + ": " + (BluetoothDevice.ACTION_ACL_CONNECTED.equals(a) ? "abierto" : "cerrado"));
            } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(a)) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                int st = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1);
                log("Vínculo con " + nameOf(d) + ": " + bondName(st));
                if (st == BluetoothDevice.BOND_BONDED && d != null && d.getAddress().equals(savedTv(HidService.this))
                        && hid != null && host == null) {
                    // recién vinculada (desde la TV o desde aquí): intentar ya
                    pendingBond = null;
                    attempts = 0;
                    main.postDelayed(HidService.this::connectSaved, 1500);
                    return;
                }
                if (d != null && d.equals(pendingBond) && st == BluetoothDevice.BOND_BONDED) {
                    pendingBond = null;
                    if (hid != null && host == null) { try { hid.connect(d); } catch (Exception ignored) { } }
                }
            }
        }
    };

    // ---------------------------------------------------------------- enviar a la TV
    private void send(int id, byte[] data) {
        hidH.post(() -> {
            if (ble != null) { main.post(() -> { BleHid b = ble; if (b != null) b.send(id, data); }); return; }
            BluetoothHidDevice h = hid;
            BluetoothDevice d = host;
            if (h == null || d == null) return;
            try { h.sendReport(d, id, data); } catch (Exception ignored) { }
        });
    }

    private void pause(int ms) { hidH.post(() -> SystemClock.sleep(ms)); }

    /** Tecla del teclado apretada (down) o soltada. */
    void key(int code, boolean down) { keyMod(0, code, down); }

    void keyMod(int mod, int code, boolean down) {
        send(Keys.ID_TECLADO, down ? new byte[]{(byte) mod, 0, (byte) code, 0, 0, 0, 0, 0} : new byte[8]);
    }

    /** Tecla del control multimedia apretada o soltada. */
    void media(int usage, boolean down) {
        send(Keys.ID_MEDIA, down ? new byte[]{(byte) (usage & 0xFF), (byte) ((usage >> 8) & 0xFF)} : new byte[2]);
    }

    /** Toque rápido de una tecla. */
    void tap(int mod, int code) {
        keyMod(mod, code, true);
        pause(18);
        keyMod(0, 0, false);
        pause(12);
    }

    void mediaTap(int usage) {
        media(usage, true);
        pause(40);
        media(0, false);
        pause(12);
    }

    /** Escribe texto letra por letra (las letras sin tecla se saltan). */
    void type(CharSequence s) {
        for (int i = 0; i < s.length(); i++) {
            int[] k = Keys.forChar(s.charAt(i));
            if (k != null) tap(k[0], k[1]);
        }
    }

    /** Mouse: botones (1 izq, 2 der), movimiento y rueda, cada uno de -127 a 127. */
    void mouse(int buttons, int dx, int dy, int wheel) {
        send(Keys.ID_MOUSE, new byte[]{(byte) buttons, (byte) clamp(dx), (byte) clamp(dy), (byte) clamp(wheel)});
    }

    /** Clic: aprieta y suelta un botón (los mantenidos siguen apretados). */
    void click(int held, int button) {
        mouse(held | button, 0, 0, 0);
        pause(35);
        mouse(held, 0, 0, 0);
        pause(10);
    }

    private static int clamp(int v) { return Math.max(-127, Math.min(127, v)); }

    // ---------------------------------------------------------------- avisos
    private void setState(int s) {
        state = s;
        notifyUi();
        updateNotification();
    }

    private void notifyUi() {
        main.post(() -> { Listener l = listener; if (l != null) l.onState(); });
    }

    static String nameOf(BluetoothDevice d) {
        if (d == null) return "la TV";
        String n = null;
        try { n = d.getName(); } catch (Exception ignored) { }
        return n != null && !n.isEmpty() ? n : d.getAddress();
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CANAL) == null) {
            NotificationChannel ch = new NotificationChannel(CANAL, "Conexión con la TV", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, RemoteActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, HidService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CANAL) : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_noti)
                .setContentTitle("MotoMoto")
                .setContentText(stateText())
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_noti), "Desconectar", stop).build())
                .build();
    }

    private void goForeground() {
        Notification n = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTI, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            else startForeground(NOTI, n);
        } catch (Exception e) {
            // sin permiso Bluetooth Android no deja el servicio en primer plano
            stopSelf();
        }
    }

    private void updateNotification() {
        if (closing) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) { try { nm.notify(NOTI, buildNotification()); } catch (Exception ignored) { } }
    }
}
