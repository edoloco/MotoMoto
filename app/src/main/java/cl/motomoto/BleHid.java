package cl.motomoto;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Control por Bluetooth LE (HID sobre GATT, "HOGP"): así funcionan los controles remotos de Android TV.
 * El teléfono se anuncia con el servicio HID y la TV lo encuentra en "Vincular accesorio", lo vincula y se conecta
 * ella; después se reconecta sola cada vez que el teléfono vuelve a anunciarse.
 *
 * Todo corre en el hilo principal. Las notificaciones (las teclas) salen de a una: la siguiente cuando Android
 * avisa que salió la anterior (onNotificationSent).
 */
@SuppressLint("MissingPermission")
final class BleHid {

    interface Events {
        void onConnected(BluetoothDevice d);
        void onDisconnected(BluetoothDevice d);
        void onReady(BluetoothDevice d); // la TV activó las notificaciones: ya llegan las teclas
        void onAdvertising(boolean on, String error);
    }

    private static UUID u16(int v) { return UUID.fromString(String.format("%08x-0000-1000-8000-00805f9b34fb", v)); }

    static final UUID S_HID = u16(0x1812), S_INFO = u16(0x180A), S_BATERIA = u16(0x180F);
    private static final UUID C_HID_INFO = u16(0x2A4A), C_REPORT_MAP = u16(0x2A4B), C_CONTROL = u16(0x2A4C),
            C_REPORT = u16(0x2A4D), C_PROTOCOLO = u16(0x2A4E), C_PNP = u16(0x2A50), C_FABRICANTE = u16(0x2A29),
            C_BATERIA = u16(0x2A19), D_CCCD = u16(0x2902), D_REPORT_REF = u16(0x2908);

    private final Context ctx;
    private final Events ev;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BluetoothManager bm;
    private final BluetoothAdapter adapter;
    private BluetoothGattServer server;
    private BluetoothLeAdvertiser advertiser;
    private boolean advertising, started, servicesReady;

    private final ArrayDeque<BluetoothGattService> pendingServices = new ArrayDeque<>();
    private final Map<Integer, BluetoothGattCharacteristic> reports = new HashMap<>();
    private final Set<String> notifyOn = new HashSet<>(); // "direccion/uuidDescriptor@instancia" con CCCD activo
    private BluetoothDevice host;

    // cola de notificaciones
    private final ArrayDeque<Object[]> queue = new ArrayDeque<>();
    private boolean sending;
    private int fails;
    private final Runnable sendTimeout = () -> { sending = false; pump(); };

    BleHid(Context c, Events e) {
        ctx = c;
        ev = e;
        bm = (BluetoothManager) c.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
    }

    /** ¿Puede este teléfono anunciarse como accesorio BLE? */
    boolean supported() {
        return adapter != null && adapter.isMultipleAdvertisementSupported() && adapter.getBluetoothLeAdvertiser() != null;
    }

    BluetoothDevice host() { return host; }

    // ---------------------------------------------------------------- arrancar / parar
    void start() {
        if (started || adapter == null) return;
        started = true;
        server = bm.openGattServer(ctx, callback);
        if (server == null) { HidService.log("BLE: no se pudo abrir el servidor GATT"); return; }
        pendingServices.add(infoService());
        pendingServices.add(batteryService());
        pendingServices.add(hidService());
        addNextService();
    }

    void stop() {
        started = false;
        servicesReady = false;
        stopAdvertising();
        main.removeCallbacksAndMessages(null);
        queue.clear();
        if (server != null) {
            try { if (host != null) server.cancelConnection(host); } catch (Exception ignored) { }
            try { server.clearServices(); } catch (Exception ignored) { }
            try { server.close(); } catch (Exception ignored) { }
        }
        server = null;
        host = null;
    }

    private void addNextService() {
        BluetoothGattService s = pendingServices.poll();
        if (s == null) {
            servicesReady = true;
            HidService.log("BLE: servicios listos (HID, batería, información)");
            startAdvertising();
            return;
        }
        if (!server.addService(s)) HidService.log("BLE: no se pudo agregar un servicio");
    }

    // ---------------------------------------------------------------- servicios
    private BluetoothGattService infoService() {
        BluetoothGattService s = new BluetoothGattService(S_INFO, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        // PnP ID: origen USB (2), fabricante y producto genéricos, versión 1.0
        s.addCharacteristic(readOnly(C_PNP, new byte[]{0x02, 0x6B, 0x1D, 0x46, 0x02, 0x00, 0x01}, false));
        s.addCharacteristic(readOnly(C_FABRICANTE, "MotoMoto".getBytes(), false));
        return s;
    }

    private BluetoothGattService batteryService() {
        BluetoothGattService s = new BluetoothGattService(S_BATERIA, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        BluetoothGattCharacteristic c = new BluetoothGattCharacteristic(C_BATERIA,
                BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ);
        c.setValue(new byte[]{100});
        c.addDescriptor(cccd());
        s.addCharacteristic(c);
        return s;
    }

    private BluetoothGattService hidService() {
        BluetoothGattService s = new BluetoothGattService(S_HID, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        // HID 1.11, sin país, "normalmente conectable"
        s.addCharacteristic(readOnly(C_HID_INFO, new byte[]{0x11, 0x01, 0x00, 0x02}, true));
        s.addCharacteristic(readOnly(C_REPORT_MAP, Keys.DESCRIPTOR, true));
        BluetoothGattCharacteristic control = new BluetoothGattCharacteristic(C_CONTROL,
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE, BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED);
        control.setValue(new byte[]{0});
        s.addCharacteristic(control);
        BluetoothGattCharacteristic proto = new BluetoothGattCharacteristic(C_PROTOCOLO,
                BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED | BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED);
        proto.setValue(new byte[]{0x01}); // modo informes
        s.addCharacteristic(proto);
        addReport(s, Keys.ID_TECLADO, 8);
        addReport(s, Keys.ID_MEDIA, 2);
        addReport(s, Keys.ID_MOUSE, 4);
        return s;
    }

    private void addReport(BluetoothGattService s, int id, int len) {
        BluetoothGattCharacteristic c = new BluetoothGattCharacteristic(C_REPORT,
                BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED);
        c.setValue(new byte[len]);
        c.addDescriptor(cccd());
        BluetoothGattDescriptor ref = new BluetoothGattDescriptor(D_REPORT_REF, BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED);
        ref.setValue(new byte[]{(byte) id, 0x01}); // informe de entrada
        c.addDescriptor(ref);
        s.addCharacteristic(c);
        reports.put(id, c);
    }

    private static BluetoothGattCharacteristic readOnly(UUID id, byte[] value, boolean encrypted) {
        BluetoothGattCharacteristic c = new BluetoothGattCharacteristic(id, BluetoothGattCharacteristic.PROPERTY_READ,
                encrypted ? BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED : BluetoothGattCharacteristic.PERMISSION_READ);
        c.setValue(value);
        return c;
    }

    private static BluetoothGattDescriptor cccd() {
        BluetoothGattDescriptor d = new BluetoothGattDescriptor(D_CCCD,
                BluetoothGattDescriptor.PERMISSION_READ | BluetoothGattDescriptor.PERMISSION_WRITE);
        d.setValue(new byte[]{0, 0});
        return d;
    }

    // ---------------------------------------------------------------- anunciarse
    void startAdvertising() {
        // primero los servicios: si la TV se conecta antes, no encuentra el control
        if (!started || !servicesReady || advertising || server == null || adapter == null) return;
        advertiser = adapter.getBluetoothLeAdvertiser();
        if (advertiser == null) { ev.onAdvertising(false, "el Bluetooth no deja anunciarse"); return; }
        AdvertiseSettings set = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true)
                .setTimeout(0)
                .build();
        // UUID HID + nombre en el anuncio principal (así lo ven también los que no piden respuesta de búsqueda)
        AdvertiseData data = new AdvertiseData.Builder()
                .addServiceUuid(new ParcelUuid(S_HID))
                .setIncludeTxPowerLevel(false)
                .setIncludeDeviceName(true)
                .build();
        AdvertiseData scan = new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(S_BATERIA)).build();
        try {
            advertiser.startAdvertising(set, data, scan, advCallback);
        } catch (Exception e) {
            HidService.log("BLE: anunciarse falló: " + e);
            ev.onAdvertising(false, String.valueOf(e.getMessage()));
        }
    }

    void stopAdvertising() {
        if (advertiser != null && advertising) { try { advertiser.stopAdvertising(advCallback); } catch (Exception ignored) { } }
        advertising = false;
    }

    private final AdvertiseCallback advCallback = new AdvertiseCallback() {
        @Override public void onStartSuccess(AdvertiseSettings s) {
            advertising = true;
            HidService.log("BLE: anunciándose como control (nombre: " + safeName() + ")");
            ev.onAdvertising(true, null);
        }

        @Override public void onStartFailure(int code) {
            advertising = false;
            String why = code == ADVERTISE_FAILED_ALREADY_STARTED ? "ya estaba" : code == ADVERTISE_FAILED_DATA_TOO_LARGE ? "nombre muy largo"
                    : code == ADVERTISE_FAILED_FEATURE_UNSUPPORTED ? "este teléfono no puede" : code == ADVERTISE_FAILED_TOO_MANY_ADVERTISERS ? "demasiados anuncios" : "error " + code;
            HidService.log("BLE: no se pudo anunciar (" + why + ")");
            if (code == ADVERTISE_FAILED_ALREADY_STARTED) { advertising = true; return; }
            if (code == ADVERTISE_FAILED_DATA_TOO_LARGE) {
                // sin el nombre en la respuesta de búsqueda
                try {
                    advertiser.startAdvertising(new AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).setConnectable(true).setTimeout(0).build(),
                            new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(S_HID)).build(), advCallback);
                    return;
                } catch (Exception ignored) { }
            }
            ev.onAdvertising(false, why);
        }
    };

    private String safeName() { try { return adapter.getName(); } catch (Exception e) { return "?"; } }

    /** Pide a Android reconectar en segundo plano con la TV ya vinculada (además de anunciarse). */
    void connectBack(BluetoothDevice d) {
        if (server == null || d == null || host != null) return;
        try { server.connect(d, true); } catch (Exception ignored) { }
    }

    // ---------------------------------------------------------------- servidor GATT
    private final BluetoothGattServerCallback callback = new BluetoothGattServerCallback() {
        @Override public void onServiceAdded(int status, BluetoothGattService s) {
            main.post(() -> {
                if (status != BluetoothGatt.GATT_SUCCESS) HidService.log("BLE: servicio rechazado (" + status + ")");
                if (server != null) addNextService();
            });
        }

        @Override public void onConnectionStateChange(BluetoothDevice d, int status, int state) {
            main.post(() -> {
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    HidService.log("BLE: " + HidService.nameOf(d) + " se conectó (" + bond(d) + ")");
                    host = d;
                    stopAdvertising();
                    ev.onConnected(d);
                    // si ya estaban vinculados y la TV había activado avisos, quedan activos al reconectar
                    if (anyNotify(d)) ev.onReady(d);
                } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    HidService.log("BLE: " + HidService.nameOf(d) + " se desconectó (" + status + ")");
                    if (host != null && host.equals(d)) {
                        host = null;
                        queue.clear();
                        sending = false;
                        ev.onDisconnected(d);
                    }
                    startAdvertising();
                }
            });
        }

        @Override public void onCharacteristicReadRequest(BluetoothDevice d, int req, int offset, BluetoothGattCharacteristic c) {
            byte[] v = c.getValue() != null ? c.getValue() : new byte[0];
            if (C_REPORT_MAP.equals(c.getUuid()) && offset == 0) HidService.log("BLE: la TV lee el mapa de teclas");
            respond(d, req, offset, v);
        }

        @Override public void onDescriptorReadRequest(BluetoothDevice d, int req, int offset, BluetoothGattDescriptor desc) {
            byte[] v;
            if (D_CCCD.equals(desc.getUuid())) v = notifyOn.contains(key(d, desc)) ? new byte[]{1, 0} : new byte[]{0, 0};
            else v = desc.getValue() != null ? desc.getValue() : new byte[0];
            respond(d, req, offset, v);
        }

        @Override public void onCharacteristicWriteRequest(BluetoothDevice d, int req, BluetoothGattCharacteristic c, boolean prepared,
                                                           boolean responseNeeded, int offset, byte[] value) {
            if (C_PROTOCOLO.equals(c.getUuid()) && value != null && value.length > 0) {
                c.setValue(value);
                HidService.log("BLE: la TV pide protocolo " + (value[0] == 0 ? "arranque" : "informes"));
            }
            if (responseNeeded && server != null) server.sendResponse(d, req, BluetoothGatt.GATT_SUCCESS, 0, null);
        }

        @Override public void onDescriptorWriteRequest(BluetoothDevice d, int req, BluetoothGattDescriptor desc, boolean prepared,
                                                       boolean responseNeeded, int offset, byte[] value) {
            if (D_CCCD.equals(desc.getUuid()) && value != null && value.length > 0) {
                String k = key(d, desc);
                boolean on = (value[0] & 0x01) != 0;
                main.post(() -> {
                    boolean before = anyNotify(d);
                    if (on) notifyOn.add(k); else notifyOn.remove(k);
                    HidService.log("BLE: avisos " + (on ? "activados" : "apagados") + " en " + what(desc.getCharacteristic()));
                    if (!before && on) ev.onReady(d);
                });
            }
            if (responseNeeded && server != null) server.sendResponse(d, req, BluetoothGatt.GATT_SUCCESS, 0, null);
        }

        @Override public void onNotificationSent(BluetoothDevice d, int status) {
            main.post(() -> {
                main.removeCallbacks(sendTimeout);
                sending = false;
                pump();
            });
        }

        @Override public void onMtuChanged(BluetoothDevice d, int mtu) {
            HidService.log("BLE: MTU " + mtu);
        }
    };

    private void respond(BluetoothDevice d, int req, int offset, byte[] v) {
        if (server == null) return;
        if (offset > v.length) { server.sendResponse(d, req, BluetoothGatt.GATT_INVALID_OFFSET, offset, null); return; }
        server.sendResponse(d, req, BluetoothGatt.GATT_SUCCESS, offset, Arrays.copyOfRange(v, offset, v.length));
    }

    private static String key(BluetoothDevice d, BluetoothGattDescriptor desc) {
        BluetoothGattCharacteristic c = desc.getCharacteristic();
        return d.getAddress() + "/" + (c != null ? c.getUuid() + "@" + c.getInstanceId() : "?");
    }

    private boolean anyNotify(BluetoothDevice d) {
        String p = d.getAddress() + "/";
        for (String k : notifyOn) if (k.startsWith(p)) return true;
        return false;
    }

    private String what(BluetoothGattCharacteristic c) {
        if (c == null) return "?";
        for (Map.Entry<Integer, BluetoothGattCharacteristic> e : reports.entrySet())
            if (e.getValue() == c) return e.getKey() == Keys.ID_TECLADO ? "teclado" : e.getKey() == Keys.ID_MEDIA ? "multimedia" : "mouse";
        return C_BATERIA.equals(c.getUuid()) ? "batería" : c.getUuid().toString().substring(4, 8);
    }

    private static String bond(BluetoothDevice d) {
        int b = d.getBondState();
        return b == BluetoothDevice.BOND_BONDED ? "vinculada" : b == BluetoothDevice.BOND_BONDING ? "vinculando" : "sin vincular";
    }

    // ---------------------------------------------------------------- enviar teclas
    /** Encola un informe (sin el número: lo dice la "referencia" de cada característica). Llamar en el hilo principal. */
    void send(int id, byte[] data) {
        if (host == null || server == null) return;
        queue.add(new Object[]{id, data});
        while (queue.size() > 64) queue.poll(); // si la TV no recibe, no acumular para siempre
        pump();
    }

    @SuppressWarnings("deprecation")
    private void pump() {
        if (sending || host == null || server == null) return;
        Object[] next = queue.poll();
        if (next == null) return;
        BluetoothGattCharacteristic c = reports.get((Integer) next[0]);
        if (c == null) { pump(); return; }
        byte[] v = (byte[]) next[1];
        boolean ok;
        try {
            if (Build.VERSION.SDK_INT >= 33) ok = server.notifyCharacteristicChanged(host, c, false, v) == BluetoothGatt.GATT_SUCCESS;
            else { c.setValue(v); ok = server.notifyCharacteristicChanged(host, c, false); }
        } catch (Exception e) { ok = false; }
        if (ok) {
            fails = 0;
            sending = true;
            main.postDelayed(sendTimeout, 120); // por si Android no avisa
        } else {
            // ocupado: reintentar en un momento (y soltar el informe si no sale)
            if (++fails < 20) queue.addFirst(next); else fails = 0;
            main.postDelayed(this::pump, 15);
        }
    }
}
