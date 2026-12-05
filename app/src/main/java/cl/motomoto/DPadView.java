package cl.motomoto;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/** La cruz redonda: arriba, abajo, izquierda, derecha y OK al centro. Mantener apretado = la TV repite. */
final class DPadView extends View {

    interface Pad { void key(int code, boolean down); }

    private static final int NADA = -1, OK = 0, ARRIBA = 1, DERECHA = 2, ABAJO = 3, IZQUIERDA = 4;
    private static final int[] CODIGO = {Keys.ENTER, Keys.ARRIBA, Keys.DERECHA, Keys.ABAJO, Keys.IZQUIERDA};

    private final Pad pad;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tri = new Path();
    private int pressed = NADA;

    DPadView(Context c, Pad pad) {
        super(c);
        this.pad = pad;
        setContentDescription("Cruz de dirección con OK");
    }

    @Override protected void onMeasure(int w, int h) {
        int size = Math.min(MeasureSpec.getSize(w), MeasureSpec.getSize(h));
        int max = Ui.dp(getContext(), 290);
        size = Math.min(size, max);
        setMeasuredDimension(resolveSize(size, w), resolveSize(size, h));
    }

    private float cx() { return getWidth() / 2f; }
    private float cy() { return getHeight() / 2f; }
    private float r() { return Math.min(getWidth(), getHeight()) / 2f - Ui.dp(getContext(), 4); }

    @Override protected void onDraw(Canvas c) {
        float cx = cx(), cy = cy(), r = r(), inner = r * 0.38f;
        // anillo
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.BOTON);
        c.drawCircle(cx, cy, r, p);
        // zona apretada
        if (pressed >= ARRIBA) {
            p.setColor(Ui.BOTON_CLARO);
            float start = (pressed - 1) * 90 - 135; // arriba = de -135° a -45°
            c.drawArc(cx - r, cy - r, cx + r, cy + r, start, 90, true, p);
        }
        // separadores diagonales
        p.setColor(Ui.FONDO);
        p.setStrokeWidth(Ui.dp(getContext(), 3));
        float d = (float) (r / Math.sqrt(2));
        c.drawLine(cx - d, cy - d, cx + d, cy + d, p);
        c.drawLine(cx - d, cy + d, cx + d, cy - d, p);
        // flechas
        p.setColor(Ui.TEXTO);
        float a = r * 0.11f, mid = (r + inner) / 2f;
        arrow(c, cx, cy - mid, a, 0);
        arrow(c, cx + mid, cy, a, 1);
        arrow(c, cx, cy + mid, a, 2);
        arrow(c, cx - mid, cy, a, 3);
        // OK
        p.setColor(Ui.FONDO);
        c.drawCircle(cx, cy, inner + Ui.dp(getContext(), 4), p);
        p.setColor(pressed == OK ? 0xFFFF8A6E : Ui.ACENTO);
        c.drawCircle(cx, cy, inner, p);
        p.setColor(Ui.TEXTO);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(inner * 0.5f);
        p.setFakeBoldText(true);
        c.drawText("OK", cx, cy - (p.descent() + p.ascent()) / 2f, p);
    }

    /** Triángulo que apunta: 0 arriba, 1 derecha, 2 abajo, 3 izquierda. */
    private void arrow(Canvas c, float x, float y, float a, int dir) {
        tri.reset();
        switch (dir) {
            case 0: tri.moveTo(x, y - a); tri.lineTo(x + a, y + a * 0.6f); tri.lineTo(x - a, y + a * 0.6f); break;
            case 1: tri.moveTo(x + a, y); tri.lineTo(x - a * 0.6f, y + a); tri.lineTo(x - a * 0.6f, y - a); break;
            case 2: tri.moveTo(x, y + a); tri.lineTo(x - a, y - a * 0.6f); tri.lineTo(x + a, y - a * 0.6f); break;
            default: tri.moveTo(x - a, y); tri.lineTo(x + a * 0.6f, y - a); tri.lineTo(x + a * 0.6f, y + a); break;
        }
        tri.close();
        c.drawPath(tri, p);
    }

    private int zone(float x, float y) {
        float dx = x - cx(), dy = y - cy();
        double dist = Math.hypot(dx, dy);
        if (dist > r() * 1.15) return NADA;
        if (dist < r() * 0.38f) return OK;
        if (Math.abs(dx) > Math.abs(dy)) return dx > 0 ? DERECHA : IZQUIERDA;
        return dy > 0 ? ABAJO : ARRIBA;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                int z = zone(e.getX(), e.getY());
                if (z == NADA) return false;
                pressed = z;
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                pad.key(CODIGO[z], true);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (pressed != NADA) {
                    pad.key(CODIGO[pressed], false);
                    pressed = NADA;
                    invalidate();
                    if (e.getActionMasked() == MotionEvent.ACTION_UP) performClick();
                }
                return true;
            default:
                return true;
        }
    }

    @Override public boolean performClick() { return super.performClick(); }
}
