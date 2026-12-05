package cl.motomoto;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * La pantalla del control remoto. Arriba el estado de la conexión; al centro la cruz (o mouse, texto, números);
 * abajo volumen, multimedia y canales. Todo lo que se toca va a HidService, que lo manda a la TV.
 */
public final class RemoteActivity extends Activity implements HidService.Listener {

    private static final int PEDIR_PERMISOS = 40, PEDIR_BT = 42;

    private TextView status, dot;
    private FrameLayout zona;
    private View panelCruz, panelMouse, panelTexto, panelNumeros;
    private final List<TextView> modos = new ArrayList<>();
    private EditText campo;
    private String enviado = "";
    private boolean pickerShown, avisoSinTv;

    // ---------------------------------------------------------------- ciclo de vida
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(build());
        if (hasPermissions()) startService();
        else requestPermissions(neededPermissions(), PEDIR_PERMISOS);
        Updater.checkQuiet(this);
    }

    @Override protected void onResume() {
        super.onResume();
        HidService.setListener(this);
        HidService.setUiVisible(true);
        if (hasPermissions() && HidService.get() == null) startService();
        onState();
    }

    @Override protected void onPause() {
        HidService.setUiVisible(false);
        HidService.setListener(null);
        super.onPause();
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code != PEDIR_PERMISOS) return;
        if (hasPermissions()) startService();
        else new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Falta un permiso")
                .setMessage("MotoMoto necesita el permiso de \"Dispositivos cercanos\" (Bluetooth) para hablar con la TV.")
                .setPositiveButton("Pedir otra vez", (d, w) -> requestPermissions(neededPermissions(), PEDIR_PERMISOS))
                .setNeutralButton("Abrir ajustes", (d, w) -> {
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:" + getPackageName())));
                    } catch (Exception ignored) { }
                })
                .show();
    }

    private String[] neededPermissions() {
        List<String> p = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            p.add(Manifest.permission.BLUETOOTH_CONNECT);
            p.add(Manifest.permission.BLUETOOTH_SCAN);
            p.add(Manifest.permission.BLUETOOTH_ADVERTISE);
        }
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS);
        return p.toArray(new String[0]);
    }

    /** Lo indispensable: conectar por Bluetooth (la notificación es opcional). */
    private boolean hasPermissions() {
        if (Build.VERSION.SDK_INT < 31) return true;
        return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private void startService() {
        BluetoothAdapter ad = adapter();
        if (ad != null && !ad.isEnabled()) askBluetoothOn();
        try { HidService.start(this); } catch (Exception e) {
            Toast.makeText(this, "No se pudo iniciar la conexión: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private BluetoothAdapter adapter() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        return bm != null ? bm.getAdapter() : null;
    }

    @SuppressWarnings("deprecation")
    private void askBluetoothOn() {
        try { startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), PEDIR_BT); } catch (Exception ignored) { }
    }

    /** Cambió algo en la conexión. */
    @Override public void onState() {
        HidService s = HidService.get();
        int st = s != null ? s.state() : -1;
        status.setText(s != null ? s.stateText() : (hasPermissions() ? "Desconectado · toca para conectar" : "Falta el permiso Bluetooth"));
        int color = st == HidService.CONECTADO ? Ui.VERDE
                : st == HidService.CONECTANDO || st == HidService.PREPARANDO || st == HidService.VISIBLE
                || st == HidService.ENLAZANDO ? Ui.AMARILLO : Ui.ROJO;
        dot.setTextColor(color);
        if (st == HidService.CONECTADO) avisoSinTv = false;
        // primera vez sin TV: abrir la lista
        if (st == HidService.VISIBLE && !pickerShown) {
            pickerShown = true;
            status.post(() -> { if (!isFinishing()) pairHelp(); });
        }
        if (st == HidService.SIN_TV && !pickerShown && HidService.savedTv(this) == null) {
            pickerShown = true;
            status.post(() -> { if (!isFinishing()) TvPicker.show(this); });
        }
    }

    private void tapStatus() {
        HidService s = HidService.get();
        if (!hasPermissions()) { requestPermissions(neededPermissions(), PEDIR_PERMISOS); return; }
        if (s == null) { startService(); return; }
        switch (s.state()) {
            case HidService.BT_APAGADO: askBluetoothOn(); break;
            case HidService.SIN_TV: TvPicker.show(this); break;
            case HidService.NO_SOPORTA:
                info("Sin modo control", "Este teléfono no trae el modo \"dispositivo HID\" de Bluetooth, que es el que deja al teléfono hacerse pasar por teclado/control. Algunas marcas lo quitan. En ese caso MotoMoto no puede funcionar en este teléfono.");
                break;
            case HidService.OCUPADO:
                info("Bluetooth ocupado", "Otra app (otro control remoto, teclado o mouse Bluetooth) está usando el modo control del teléfono. Ciérrala y vuelve a abrir MotoMoto.");
                break;
            case HidService.CORTA: cutHelp(); break;
            case HidService.VISIBLE: pairHelp(); break;
            case HidService.CONECTANDO:
                if (s.stuck()) { repairHelp(); break; }
                HidService.setUiVisible(true);
                break;
            default:
                HidService.setUiVisible(true); // reintenta ya
                Toast.makeText(this, "Buscando a " + HidService.savedTvName(this) + "…", Toast.LENGTH_SHORT).show();
        }
    }

    /** Modo Bluetooth LE: la TV busca al teléfono como si fuera un control. */
    private void pairHelp() {
        String nombre;
        try { nombre = adapter() != null ? adapter().getName() : "este teléfono"; } catch (SecurityException e) { nombre = "este teléfono"; }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Vincular con la TV")
                .setMessage("MotoMoto se está anunciando como control remoto. Déjala abierta y en la TV (Android TV):\n\n"
                        + "1. Ajustes › Control remoto y accesorios › Vincular accesorio.\n"
                        + "2. Espera a que aparezca \"" + nombre + "\" (o un equipo sin nombre) y elígelo.\n"
                        + "3. Acepta la vinculación en la TV y en el teléfono.\n\n"
                        + "Si antes vinculaste la TV y el teléfono, primero desvincúlalos en los dos.\n"
                        + "Cuando el punto de arriba se ponga verde, la TV queda guardada y luego se conecta sola.")
                .setPositiveButton("Entendido", null)
                .show();
    }

    /** La TV acepta y corta al instante: que la conexión la haga la TV (con MotoMoto abierto). */
    private void cutHelp() {
        String tv = HidService.savedTvName(this);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(tv + " corta la conexión")
                .setMessage("La TV recibe al teléfono, pero lo suelta al instante cuando es el teléfono el que llama. "
                        + "Hagamos que llame la TV. Deja MotoMoto abierto en el teléfono y en la TV (Android TV):\n\n"
                        + "1. Ajustes › Control remoto y accesorios (o Remotos y accesorios).\n"
                        + "2. Si este teléfono aparece en la lista, tócalo y elige Conectar.\n"
                        + "3. Si no aparece, toca \"Que la TV me encuentre\" aquí abajo y en la TV elige Vincular accesorio; espera a que salga el teléfono y tócalo.\n\n"
                        + "Si queda conectada, el punto de arriba se pone verde. Después, ⋮ › Diagnóstico › Copiar y mándamelo igual.")
                .setPositiveButton("Que la TV me encuentre", (d, w) -> TvPicker.makeVisible(this))
                .setNeutralButton("Probar desde el teléfono", (d, w) -> {
                    HidService s = HidService.get();
                    if (s != null) s.retryNow();
                })
                .setNegativeButton("Cerrar", null)
                .show();
    }

    /** La TV no acepta: hay que vincularla de nuevo, esta vez como control (con MotoMoto abierto). */
    private void repairHelp() {
        String tv = HidService.savedTvName(this);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(tv + " no acepta el control")
                .setMessage("La TV y el teléfono están vinculados, pero la TV no sabe que el teléfono ahora es un control. "
                        + "Hay que vincularlos de nuevo, con MotoMoto abierto:\n\n"
                        + "1. En el teléfono: Ajustes › Bluetooth › " + tv + " › Desvincular (u Olvidar).\n"
                        + "2. En la TV: en su lista de Bluetooth, borra este teléfono si aparece.\n"
                        + "3. Vuelve aquí y toca \"Que la TV me encuentre\" (abajo).\n"
                        + "4. En la TV busca accesorios Bluetooth (Google TV: Ajustes › Control remoto y accesorios › Vincular accesorio) "
                        + "y elige este teléfono. Acepta el código en los dos.\n\n"
                        + "Cuando la TV se conecte, MotoMoto la recuerda y luego se conecta sola.")
                .setPositiveButton("Abrir Bluetooth", (d, w) -> {
                    try { startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)); } catch (Exception ignored) { }
                })
                .setNeutralButton("Que la TV me encuentre", (d, w) -> TvPicker.makeVisible(this))
                .setNegativeButton("Cerrar", null)
                .show();
    }

    /** Cambia entre Bluetooth LE y clásico y reinicia la conexión. */
    private void switchMode() {
        boolean toBle = !HidService.bleMode(this);
        HidService.prefs(this).edit().putString("modo", toBle ? "ble" : "clasico").apply();
        HidService s = HidService.get();
        if (s != null) s.shutdown();
        Toast.makeText(this, toBle ? "Modo Bluetooth LE" : "Modo Bluetooth clásico", Toast.LENGTH_SHORT).show();
        pickerShown = false;
        status.postDelayed(() -> { if (!isFinishing()) startService(); }, 900);
    }

    /** Lo que pasó con la conexión, para copiarlo y mandarlo. */
    private void diagnostics() {
        HidService s = HidService.get();
        String head = "Estado: " + (s != null ? s.stateText() : "servicio apagado") + "\nTV guardada: "
                + HidService.savedTvName(this) + " (" + HidService.savedTv(this) + ")\nVersión: " + Updater.clean(Updater.installed(this))
                + " · modo " + (HidService.bleMode(this) ? "Bluetooth LE" : "clásico") + "\n";
        String txt = head + HidService.logText();
        TextView t = Ui.text(this, txt, 12, Ui.TEXTO, false);
        t.setTextIsSelectable(true);
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        int p = Ui.dp(this, 16);
        t.setPadding(p, p, p, p);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(t);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Diagnóstico")
                .setView(sv)
                .setPositiveButton("Copiar", (d, w) -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("MotoMoto", txt));
                    Toast.makeText(this, "Copiado", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cerrar", null).show();
    }

    private void info(String title, String msg) {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle(title).setMessage(msg)
                .setPositiveButton("Cerrar", null).show();
    }

    // ---------------------------------------------------------------- enviar
    private HidService ready() {
        HidService s = HidService.get();
        if (s != null && s.connected()) return s;
        if (!avisoSinTv && s != null && s.stuck()) {
            avisoSinTv = true;
            if (s.state() == HidService.CORTA) cutHelp(); else repairHelp();
            return null;
        }
        if (!avisoSinTv) {
            avisoSinTv = true;
            Toast.makeText(this, "Todavía no hay TV conectada", Toast.LENGTH_SHORT).show();
        }
        return null;
    }

    private void key(int code, boolean down) { HidService s = down ? ready() : HidService.get(); if (s != null) s.key(code, down); }

    private void media(int usage, boolean down) { HidService s = down ? ready() : HidService.get(); if (s != null) s.media(usage, down); }

    private Runnable kDown(int code) { return () -> key(code, true); }
    private Runnable kUp(int code) { return () -> key(code, false); }
    private Runnable mDown(int u) { return () -> media(u, true); }
    private Runnable mUp(int u) { return () -> media(u, false); }

    // ---------------------------------------------------------------- pantalla
    private View build() {
        int pad = Ui.dp(this, 14);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.FONDO);
        root.setPadding(pad, Ui.dp(this, 10), pad, Ui.dp(this, 12));

        root.addView(header());
        root.addView(rowTop(), lp(-1, Ui.dp(this, 62), 10));

        zona = new FrameLayout(this);
        panelCruz = cruz();
        panelMouse = mouse();
        panelTexto = texto();
        panelNumeros = numeros();
        zona.addView(panelCruz, new FrameLayout.LayoutParams(-1, -1));
        zona.addView(panelMouse, new FrameLayout.LayoutParams(-1, -1));
        zona.addView(panelTexto, new FrameLayout.LayoutParams(-1, -1));
        zona.addView(panelNumeros, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams zl = new LinearLayout.LayoutParams(-1, 0, 1f);
        zl.topMargin = Ui.dp(this, 12);
        root.addView(zona, zl);

        root.addView(rowBack(), lp(-1, Ui.dp(this, 54), 12));
        root.addView(rowBottom(), lp(-1, Ui.dp(this, 128), 12));
        root.addView(modeBar(), lp(-1, Ui.dp(this, 46), 12));
        showMode(0);
        return root;
    }

    private LinearLayout.LayoutParams lp(int w, int h, int topDp) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, h);
        l.topMargin = Ui.dp(this, topDp);
        return l;
    }

    private LinearLayout.LayoutParams weight(float wgt, int marginDp) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, -1, wgt);
        int m = Ui.dp(this, marginDp);
        l.setMargins(m, 0, m, 0);
        return l;
    }

    private View header() {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = Ui.text(this, "MotoMoto", 24, Ui.TEXTO, true);
        texts.addView(title);
        LinearLayout st = new LinearLayout(this);
        st.setGravity(Gravity.CENTER_VERTICAL);
        dot = Ui.text(this, "●", 12, Ui.AMARILLO, false);
        status = Ui.text(this, "Preparando…", 13, Ui.TEXTO_SUAVE, false);
        status.setPadding(Ui.dp(this, 6), 0, 0, 0);
        status.setMaxLines(2);
        st.addView(dot);
        st.addView(status, new LinearLayout.LayoutParams(0, -2, 1f));
        texts.addView(st);
        texts.setOnClickListener(v -> tapStatus());
        h.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView menu = Ui.text(this, "⋮", 26, Ui.TEXTO, true);
        menu.setGravity(Gravity.CENTER);
        menu.setBackground(Ui.pressable(Ui.FONDO, Ui.dp(this, 22), true));
        menu.setContentDescription("Menú");
        menu.setOnClickListener(this::showMenu);
        h.addView(menu, new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)));
        return h;
    }

    private void showMenu(View anchor) {
        PopupMenu pm = new PopupMenu(this, anchor);
        pm.getMenu().add(0, 1, 0, "Elegir mi TV");
        pm.getMenu().add(0, 2, 0, "Olvidar " + HidService.savedTvName(this));
        pm.getMenu().add(0, 3, 0, "Velocidad del puntero");
        pm.getMenu().add(0, 4, 0, "Ayuda");
        pm.getMenu().add(0, 7, 0, "Diagnóstico de la conexión");
        pm.getMenu().add(0, 8, 0, HidService.bleMode(this) ? "Usar Bluetooth clásico (otras TV)" : "Usar Bluetooth LE (Android TV)");
        pm.getMenu().add(0, 5, 0, "Buscar actualización (" + Updater.clean(Updater.installed(this)) + ")");
        pm.getMenu().add(0, 6, 0, "Desconectar y cerrar");
        pm.getMenu().findItem(2).setVisible(HidService.savedTv(this) != null);
        pm.setOnMenuItemClickListener(it -> {
            HidService s = HidService.get();
            switch (it.getItemId()) {
                case 1: TvPicker.show(this); break;
                case 2: if (s != null) s.forget(); else HidService.prefs(this).edit().remove("tv").remove("tvName").apply(); onState(); break;
                case 3: speedDialog(); break;
                case 4: info("Cómo funciona", HELP); break;
                case 5: Updater.check(this); break;
                case 6: if (s != null) s.shutdown(); finishAndRemoveTask(); break;
                case 7: diagnostics(); break;
                case 8: switchMode(); break;
                default: break;
            }
            return true;
        });
        pm.show();
    }

    private static final String HELP =
            "MotoMoto hace que el teléfono se presente ante la TV como un control + teclado + mouse Bluetooth.\n\n"
            + "1. Toca el estado (arriba) o ⋮ › Elegir mi TV y elige tu TV. Si no aparece, usa \"Que la TV encuentre el teléfono\" "
            + "y agrégalo desde los ajustes Bluetooth de la TV.\n"
            + "2. Desde ahí, cada vez que abras MotoMoto se conecta sola a esa TV (y reintenta si la TV estaba apagada).\n"
            + "3. Mientras está conectada queda un aviso fijo; \"Desconectar\" la suelta.\n\n"
            + "Funciona mejor con Google TV / Android TV. Samsung y LG aceptan casi siempre flechas, OK, volumen y el mouse; "
            + "algunos botones (Inicio, Canal) dependen de la marca. Encender la TV apagada por Bluetooth casi nunca se puede.\n\n"
            + "Texto: escribe sin tildes; la TV supone teclado en inglés, así que algún símbolo puede cambiar.";

    private void speedDialog() {
        String[] ops = {"Lenta", "Normal", "Rápida", "Muy rápida"};
        float[] vals = {0.9f, 1.6f, 2.4f, 3.4f};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Velocidad del puntero")
                .setItems(ops, (d, w) -> {
                    HidService.prefs(this).edit().putFloat("speed", vals[w]).apply();
                    ((TouchpadView) ((ViewGroup) panelMouse).getChildAt(0)).speed = vals[w];
                }).show();
    }

    /** ⏻ · ☰ Menú · ⌂ Inicio · 🔇 */
    private View rowTop() {
        LinearLayout r = new LinearLayout(this);
        TextView power = Ui.key(this, "Apagar", null, 0xFF4A2326, false, mDown(Keys.POWER), mUp(Keys.POWER));
        power.setTextSize(11);
        power.setTextColor(Ui.TEXTO_SUAVE);
        power.setCompoundDrawablesWithIntrinsicBounds(null, getDrawable(R.drawable.ic_power), null, null);
        power.setCompoundDrawablePadding(Ui.dp(this, 2));
        power.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 6));
        r.addView(power, weight(1, 4));
        r.addView(Ui.key(this, "☰", "Menú", Ui.BOTON, false, mDown(Keys.MENU), mUp(Keys.MENU)), weight(1, 4));
        r.addView(Ui.key(this, "⌂", "Inicio", Ui.BOTON, false, mDown(Keys.INICIO), mUp(Keys.INICIO)), weight(1, 4));
        r.addView(Ui.key(this, "🔇", "Silencio", Ui.BOTON, false, mDown(Keys.SILENCIO), mUp(Keys.SILENCIO)), weight(1, 4));
        return r;
    }

    /** ↩ Atrás · ⏯ · ⏹ */
    private View rowBack() {
        LinearLayout r = new LinearLayout(this);
        r.addView(Ui.key(this, "↩  Atrás", null, Ui.BOTON, false, mDown(Keys.ATRAS), mUp(Keys.ATRAS)), weight(1.4f, 4));
        r.addView(Ui.key(this, "⏯", null, Ui.BOTON, false, mDown(Keys.PLAY_PAUSA), mUp(Keys.PLAY_PAUSA)), weight(1, 4));
        r.addView(Ui.key(this, "⏹", null, Ui.BOTON, false, mDown(Keys.DETENER), mUp(Keys.DETENER)), weight(1, 4));
        for (int i = 0; i < r.getChildCount(); i++) ((TextView) r.getChildAt(i)).setTextSize(18);
        return r;
    }

    /** Volumen (columna) · multimedia (2×2) · Canal (columna). */
    private View rowBottom() {
        LinearLayout r = new LinearLayout(this);
        r.addView(rocker("VOL", Keys.VOL_MAS, Keys.VOL_MENOS, "＋", "－"), weight(1, 4));
        GridLayout g = new GridLayout(this);
        g.setColumnCount(2);
        g.setRowCount(2);
        int[][] mm = {{Keys.ANTERIOR}, {Keys.SIGUIENTE}, {Keys.RETROCEDER}, {Keys.ADELANTAR}};
        String[] lab = {"⏮", "⏭", "⏪", "⏩"};
        for (int i = 0; i < 4; i++) {
            TextView k = Ui.key(this, lab[i], null, Ui.BOTON, false, mDown(mm[i][0]), mUp(mm[i][0]));
            k.setTextSize(18);
            GridLayout.LayoutParams gl = new GridLayout.LayoutParams(GridLayout.spec(i / 2, 1f), GridLayout.spec(i % 2, 1f));
            gl.width = 0;
            gl.height = 0;
            int m = Ui.dp(this, 3);
            gl.setMargins(m, m, m, m);
            g.addView(k, gl);
        }
        r.addView(g, weight(1.6f, 4));
        r.addView(rocker("CANAL", Keys.CANAL_MAS, Keys.CANAL_MENOS, "∧", "∨"), weight(1, 4));
        return r;
    }

    private View rocker(String name, int up, int down, String upLabel, String downLabel) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackground(Ui.shape(Ui.BOTON, Ui.dp(this, 22), false));
        TextView a = Ui.key(this, upLabel, null, Ui.BOTON, false, mDown(up), mUp(up));
        TextView n = Ui.text(this, name, 11, Ui.TEXTO_SUAVE, true);
        n.setGravity(Gravity.CENTER);
        TextView b = Ui.key(this, downLabel, null, Ui.BOTON, false, mDown(down), mUp(down));
        col.addView(a, new LinearLayout.LayoutParams(-1, 0, 1f));
        col.addView(n, new LinearLayout.LayoutParams(-1, -2));
        col.addView(b, new LinearLayout.LayoutParams(-1, 0, 1f));
        return col;
    }

    // ---------------------------------------------------------------- modos del centro
    private View modeBar() {
        LinearLayout r = new LinearLayout(this);
        r.setBackground(Ui.shape(Ui.TARJETA, Ui.dp(this, 23), false));
        r.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        String[] names = {"✛ Cruz", "🖱 Mouse", "⌨ Texto", "123"};
        for (int i = 0; i < names.length; i++) {
            final int m = i;
            TextView t = Ui.text(this, names[i], 14, Ui.TEXTO, true);
            t.setGravity(Gravity.CENTER);
            t.setOnClickListener(v -> showMode(m));
            modos.add(t);
            r.addView(t, new LinearLayout.LayoutParams(0, -1, 1f));
        }
        return r;
    }

    private void showMode(int m) {
        View[] ps = {panelCruz, panelMouse, panelTexto, panelNumeros};
        for (int i = 0; i < ps.length; i++) ps[i].setVisibility(i == m ? View.VISIBLE : View.GONE);
        for (int i = 0; i < modos.size(); i++) {
            TextView t = modos.get(i);
            t.setBackground(i == m ? Ui.shape(Ui.ACENTO, Ui.dp(this, 19), false) : null);
            t.setTextColor(i == m ? Ui.TEXTO : Ui.TEXTO_SUAVE);
        }
        InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (m == 2) {
            campo.requestFocus();
            campo.postDelayed(() -> { if (im != null) im.showSoftInput(campo, InputMethodManager.SHOW_IMPLICIT); }, 120);
        } else if (im != null && campo != null) {
            im.hideSoftInputFromWindow(campo.getWindowToken(), 0);
            campo.clearFocus();
        }
    }

    private View cruz() {
        FrameLayout f = new FrameLayout(this);
        DPadView pad = new DPadView(this, this::key);
        f.addView(pad, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        return f;
    }

    private View mouse() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TouchpadView tp = new TouchpadView(this, new TouchpadView.Mouse() {
            @Override public void mouse(int buttons, int dx, int dy, int wheel) {
                HidService s = HidService.get();
                if (s != null && s.connected()) s.mouse(buttons, dx, dy, wheel); else ready();
            }

            @Override public void click(int held, int button) {
                HidService s = ready();
                if (s != null) s.click(held, button);
            }
        });
        tp.speed = HidService.prefs(this).getFloat("speed", 1.6f);
        col.addView(tp, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout btns = new LinearLayout(this);
        // mantener apretado "Clic" sirve para arrastrar
        btns.addView(Ui.key(this, "Clic", null, Ui.BOTON, false, () -> tp.setButtons(1), () -> tp.setButtons(0)), weight(2, 4));
        btns.addView(Ui.key(this, "Clic der.", null, Ui.BOTON, false, () -> tp.setButtons(2), () -> tp.setButtons(0)), weight(1, 4));
        for (int i = 0; i < btns.getChildCount(); i++) ((TextView) btns.getChildAt(i)).setTextSize(15);
        col.addView(btns, lp(-1, Ui.dp(this, 48), 8));
        return col;
    }

    private View texto() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        TextView help = Ui.text(this, "Lo que escribas aquí se escribe en la TV (en el buscador de YouTube, Netflix…).", 14, Ui.TEXTO_SUAVE, false);
        col.addView(help);
        campo = new EditText(this);
        campo.setHint("Escribe aquí");
        campo.setHintTextColor(Ui.TEXTO_SUAVE);
        campo.setTextColor(Ui.TEXTO);
        campo.setTextSize(18);
        campo.setSingleLine(true);
        campo.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        campo.setImeOptions(EditorInfo.IME_ACTION_SEND);
        int p = Ui.dp(this, 14);
        campo.setPadding(p, p, p, p);
        campo.setBackground(Ui.shape(Ui.TARJETA, Ui.dp(this, 14), false));
        campo.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
            @Override public void afterTextChanged(Editable e) { syncText(e.toString()); }
        });
        campo.setOnEditorActionListener((v, id, ev) -> {
            HidService s = ready();
            if (s != null) s.tap(0, Keys.ENTER);
            clearField();
            return true;
        });
        col.addView(campo, lp(-1, -2, 10));

        LinearLayout btns = new LinearLayout(this);
        btns.addView(Ui.key(this, "⌫ Borrar", null, Ui.BOTON, false, kDown(Keys.BORRAR), kUp(Keys.BORRAR)), weight(1, 4));
        btns.addView(Ui.key(this, "Espacio", null, Ui.BOTON, false, kDown(Keys.ESPACIO), kUp(Keys.ESPACIO)), weight(1, 4));
        btns.addView(Ui.key(this, "↵ Enter", null, Ui.ACENTO, false, () -> {
            HidService s = ready();
            if (s != null) s.tap(0, Keys.ENTER);
            clearField();
        }, null), weight(1, 4));
        for (int i = 0; i < btns.getChildCount(); i++) ((TextView) btns.getChildAt(i)).setTextSize(15);
        col.addView(btns, lp(-1, Ui.dp(this, 50), 10));

        TextView limpiar = Ui.text(this, "Limpiar este campo (no borra en la TV)", 13, Ui.ACENTO, false);
        limpiar.setPadding(0, Ui.dp(this, 12), 0, 0);
        limpiar.setOnClickListener(v -> clearField());
        col.addView(limpiar);
        return col;
    }

    /** Manda a la TV solo la diferencia: borra lo que cambió y escribe lo nuevo. */
    private void syncText(String now) {
        if (now.equals(enviado)) return;
        int same = 0;
        while (same < now.length() && same < enviado.length() && now.charAt(same) == enviado.charAt(same)) same++;
        HidService s = ready();
        if (s != null) {
            for (int i = same; i < enviado.length(); i++) s.tap(0, Keys.BORRAR);
            s.type(now.substring(same));
        }
        enviado = now;
    }

    private void clearField() {
        enviado = "";
        campo.setText("");
        enviado = "";
    }

    private View numeros() {
        GridLayout g = new GridLayout(this);
        g.setColumnCount(3);
        g.setRowCount(4);
        String[] lab = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "OK"};
        for (int i = 0; i < lab.length; i++) {
            TextView k;
            if (i == 9) k = Ui.key(this, lab[i], null, Ui.BOTON, false, kDown(Keys.BORRAR), kUp(Keys.BORRAR));
            else if (i == 11) k = Ui.key(this, lab[i], null, Ui.ACENTO, false, kDown(Keys.ENTER), kUp(Keys.ENTER));
            else {
                int d = Integer.parseInt(lab[i]);
                k = Ui.key(this, lab[i], null, Ui.BOTON, false, kDown(Keys.digit(d)), kUp(Keys.digit(d)));
            }
            GridLayout.LayoutParams gl = new GridLayout.LayoutParams(GridLayout.spec(i / 3, 1f), GridLayout.spec(i % 3, 1f));
            gl.width = 0;
            gl.height = 0;
            int m = Ui.dp(this, 5);
            gl.setMargins(m, m, m, m);
            g.addView(k, gl);
        }
        return g;
    }
}
