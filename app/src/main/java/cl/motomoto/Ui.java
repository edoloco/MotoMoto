package cl.motomoto;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

/** Colores y botones de MotoMoto (todo armado en código, sin XML de pantallas). */
final class Ui {
    private Ui() { }

    static final int FONDO = 0xFF14161C, TARJETA = 0xFF1F232C, BOTON = 0xFF2A2F3A, BOTON_CLARO = 0xFF363C4A,
            TEXTO = 0xFFF2F3F5, TEXTO_SUAVE = 0xFF9AA1AE, ACENTO = 0xFFFF6B4A, ROJO = 0xFFE5484D, VERDE = 0xFF3DD68C,
            AMARILLO = 0xFFF5B83D;

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static GradientDrawable shape(int color, float radiusPx, boolean oval) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        if (oval) g.setShape(GradientDrawable.OVAL); else g.setCornerRadius(radiusPx);
        return g;
    }

    static Drawable pressable(int color, float radiusPx, boolean oval) {
        return new RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), shape(color, radiusPx, oval), shape(Color.WHITE, radiusPx, oval));
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /**
     * Botón del control: símbolo grande y, si se da, una palabra chica debajo.
     * down/up se llaman al apretar y al soltar (así mantener apretado = la TV repite).
     */
    static TextView key(Context c, String symbol, String caption, int color, boolean oval, Runnable down, Runnable up) {
        TextView t = new TextView(c);
        if (caption != null) {
            android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(symbol + "\n" + caption);
            sb.setSpan(new android.text.style.RelativeSizeSpan(0.5f), symbol.length() + 1, sb.length(), 0);
            sb.setSpan(new android.text.style.ForegroundColorSpan(TEXTO_SUAVE), symbol.length() + 1, sb.length(), 0);
            t.setText(sb);
        } else t.setText(symbol);
        t.setTextColor(TEXTO);
        t.setTextSize(22);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        t.setBackground(pressable(color, dp(c, 18), oval));
        t.setContentDescription(caption != null ? caption : symbol);
        hold(t, down, up);
        return t;
    }

    /** Apretar/soltar con vibración corta. */
    @SuppressLint("ClickableViewAccessibility")
    static void hold(View v, Runnable down, Runnable up) {
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.setPressed(true);
                    if (view.getBackground() != null) view.getBackground().setHotspot(e.getX(), e.getY());
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    if (down != null) down.run();
                    return true;
                case MotionEvent.ACTION_UP:
                    view.setPressed(false);
                    if (up != null) up.run();
                    view.performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    view.setPressed(false);
                    if (up != null) up.run();
                    return true;
                default:
                    return true;
            }
        });
    }
}
