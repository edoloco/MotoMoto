package cl.motomoto;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Ventana "Elegir mi TV": equipos ya vinculados, búsqueda de equipos cercanos y la opción de dejar el teléfono
 * visible para agregarlo desde la TV. La TV elegida queda guardada y MotoMoto se conecta sola a ella.
 */
@SuppressLint("MissingPermission")
final class TvPicker {
    private TvPicker() { }

    static final int PEDIR_UBICACION = 41;

    static void show(Activity a) {
        BluetoothManager bm = (BluetoothManager) a.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm != null ? bm.getAdapter() : null;
        if (ad == null || !ad.isEnabled()) {
            Toast.makeText(a, "Primero enciende el Bluetooth", Toast.LENGTH_SHORT).show();
            return;
        }
        int pad = Ui.dp(a, 20);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(a, 8), pad, Ui.dp(a, 8));

        TextView help = Ui.text(a, "Toca tu TV en la lista. La primera vez, la TV y el teléfono pueden pedir confirmar un código: acéptalo en los dos.", 14, Ui.TEXTO_SUAVE, false);
        box.addView(help);

        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 10));
        box.addView(list);

        Set<String> seen = new HashSet<>();
        final AlertDialog[] dlg = new AlertDialog[1];

        // vinculados: primero los que parecen TV
        List<BluetoothDevice> bonded = new ArrayList<>(ad.getBondedDevices());
        bonded.sort((x, y) -> Boolean.compare(!looksLikeTv(x), !looksLikeTv(y)));
        TextView titulo = Ui.text(a, bonded.isEmpty() ? "No hay equipos vinculados todavía" : "Vinculados", 13, Ui.TEXTO, true);
        list.addView(titulo);
        for (BluetoothDevice d : bonded) addRow(a, list, d, seen, dlg);

        TextView cerca = Ui.text(a, "Cercanos", 13, Ui.TEXTO, true);
        cerca.setPadding(0, Ui.dp(a, 12), 0, 0);
        cerca.setVisibility(android.view.View.GONE);
        list.addView(cerca);

        TextView buscar = button(a, "🔍  Buscar equipos cercanos");
        box.addView(buscar);
        TextView visible = button(a, "📡  Que la TV encuentre el teléfono");
        box.addView(visible);

        BroadcastReceiver found = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                String act = i.getAction();
                if (BluetoothDevice.ACTION_FOUND.equals(act)) {
                    BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (d == null || seen.contains(d.getAddress())) return;
                    cerca.setVisibility(android.view.View.VISIBLE);
                    addRow(a, list, d, seen, dlg);
                } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(act)) {
                    buscar.setText("🔍  Buscar otra vez");
                    buscar.setEnabled(true);
                }
            }
        };
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        a.registerReceiver(found, f);

        buscar.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT < 31 && a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                a.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, PEDIR_UBICACION);
                Toast.makeText(a, "Android pide ubicación para buscar equipos. Acepta y vuelve a tocar Buscar.", Toast.LENGTH_LONG).show();
                return;
            }
            try {
                ad.cancelDiscovery();
                if (ad.startDiscovery()) { buscar.setText("Buscando…"); buscar.setEnabled(false); }
                else Toast.makeText(a, "No se pudo buscar (¿ubicación apagada?)", Toast.LENGTH_SHORT).show();
            } catch (Exception e) { Toast.makeText(a, "No se pudo buscar", Toast.LENGTH_SHORT).show(); }
        });

        visible.setOnClickListener(v -> makeVisible(a));

        ScrollView sv = new ScrollView(a);
        sv.addView(box);
        dlg[0] = new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Elegir mi TV")
                .setView(sv)
                .setNegativeButton("Cerrar", null)
                .create();
        dlg[0].setOnDismissListener(d -> {
            try { ad.cancelDiscovery(); } catch (Exception ignored) { }
            try { a.unregisterReceiver(found); } catch (Exception ignored) { }
        });
        dlg[0].show();
    }

    /** Deja el teléfono visible 3 min y explica dónde agregarlo en la TV. */
    static void makeVisible(Activity a) {
        try {
            a.startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 180));
        } catch (Exception ignored) { }
        new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Agregar desde la TV")
                .setMessage("Acepta que el teléfono quede visible y deja MotoMoto abierto. Luego, en la TV, abre:\n\n"
                        + "• Google TV / Android TV: Ajustes › Control remoto y accesorios › Vincular accesorio\n"
                        + "• Samsung: Ajustes › Conexión › Lista de dispositivos Bluetooth\n"
                        + "• LG: Ajustes › Dispositivos › Bluetooth\n\n"
                        + "Elige el nombre de este teléfono. Cuando la TV se conecte, MotoMoto la recuerda.")
                .setPositiveButton("Entendido", null)
                .show();
    }

    private static boolean looksLikeTv(BluetoothDevice d) {
        try {
            BluetoothClass c = d.getBluetoothClass();
            return c != null && c.getMajorDeviceClass() == BluetoothClass.Device.Major.AUDIO_VIDEO;
        } catch (Exception e) { return false; }
    }

    private static void addRow(Activity a, LinearLayout list, BluetoothDevice d, Set<String> seen, AlertDialog[] dlg) {
        if (!seen.add(d.getAddress())) return;
        String saved = HidService.savedTv(a);
        boolean isSaved = d.getAddress().equals(saved);
        String icon = looksLikeTv(d) ? "📺" : "🔵";
        TextView row = new TextView(a);
        row.setText(icon + "   " + HidService.nameOf(d) + (isSaved ? "   ✓" : ""));
        row.setTextSize(16);
        row.setTextColor(isSaved ? Ui.ACENTO : Ui.TEXTO);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int p = Ui.dp(a, 12);
        row.setPadding(p, p, p, p);
        row.setBackground(Ui.pressable(Ui.TARJETA, Ui.dp(a, 12), false));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(a, 6);
        list.addView(row, lp);
        row.setOnClickListener(v -> {
            HidService s = HidService.get();
            if (s == null) { HidService.start(a); Toast.makeText(a, "Preparando… toca otra vez", Toast.LENGTH_SHORT).show(); return; }
            s.pick(d);
            Toast.makeText(a, "Conectando a " + HidService.nameOf(d) + "…", Toast.LENGTH_SHORT).show();
            if (dlg[0] != null) dlg[0].dismiss();
        });
    }

    private static TextView button(Activity a, String s) {
        TextView t = Ui.text(a, s, 15, Ui.TEXTO, true);
        int p = Ui.dp(a, 14);
        t.setPadding(p, p, p, p);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Ui.pressable(Ui.BOTON, Ui.dp(a, 14), false));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(a, 8);
        t.setLayoutParams(lp);
        return t;
    }
}
