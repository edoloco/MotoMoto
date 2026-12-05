package cl.motomoto;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Panel táctil para el puntero de la TV (sirve en Samsung, LG, Android TV…):
 * deslizar = mover · tocar = clic · dos dedos arriba/abajo = desplazar · tocar con dos dedos = clic derecho.
 */
final class TouchpadView extends View {

    interface Mouse {
        void mouse(int buttons, int dx, int dy, int wheel);
        void click(int held, int button);
    }

    private final Mouse mouse;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final float slop, wheelStep;
    private float lastX, lastY, startX, startY, restX, restY, wheelRest;
    private long downAt;
    private boolean moved, twoFingers;
    private int buttons; // botones mantenidos con los botones de abajo
    float speed = 1.6f;

    TouchpadView(Context c, Mouse m) {
        super(c);
        mouse = m;
        slop = Ui.dp(c, 8);
        wheelStep = Ui.dp(c, 18);
        setContentDescription("Panel táctil del puntero");
    }

    void setButtons(int b) { buttons = b; mouse.mouse(buttons, 0, 0, 0); }

    @Override protected void onDraw(Canvas c) {
        float rad = Ui.dp(getContext(), 22);
        box.set(0, 0, getWidth(), getHeight());
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.TARJETA);
        c.drawRoundRect(box, rad, rad, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Ui.dp(getContext(), 1.5f));
        p.setColor(Ui.BOTON_CLARO);
        c.drawRoundRect(box, rad, rad, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.TEXTO_SUAVE);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(Ui.dp(getContext(), 14));
        float y = getHeight() / 2f - Ui.dp(getContext(), 20);
        c.drawText("Desliza para mover el puntero", getWidth() / 2f, y, p);
        c.drawText("Toca = clic · Dos dedos = desplazar", getWidth() / 2f, y + Ui.dp(getContext(), 22), p);
        c.drawText("Toque con dos dedos = clic derecho", getWidth() / 2f, y + Ui.dp(getContext(), 44), p);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = startX = e.getX();
                lastY = startY = e.getY();
                restX = restY = wheelRest = 0;
                downAt = e.getEventTime();
                moved = false;
                twoFingers = false;
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                twoFingers = true;
                lastY = avgY(e);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (e.getPointerCount() >= 2) {
                    float y = avgY(e);
                    wheelRest += (lastY - y) / wheelStep; // dedos hacia arriba = subir la página
                    lastY = y;
                    int steps = (int) wheelRest;
                    if (steps != 0) { wheelRest -= steps; moved = true; mouse.mouse(buttons, 0, 0, steps); }
                    return true;
                }
                if (twoFingers) return true; // queda un dedo después de desplazar: no mover
                float x = e.getX(), y = e.getY();
                if (!moved && Math.hypot(x - startX, y - startY) < slop) return true;
                moved = true;
                restX += (x - lastX) * speed;
                restY += (y - lastY) * speed;
                lastX = x;
                lastY = y;
                int dx = (int) restX, dy = (int) restY;
                if (dx != 0 || dy != 0) {
                    restX -= dx;
                    restY -= dy;
                    // a pasos de 127 como máximo
                    while (dx != 0 || dy != 0) {
                        int sx = Math.max(-127, Math.min(127, dx)), sy = Math.max(-127, Math.min(127, dy));
                        mouse.mouse(buttons, sx, sy, 0);
                        dx -= sx;
                        dy -= sy;
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!moved && e.getEventTime() - downAt < 300) {
                    int b = twoFingers ? 2 : 1;
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    mouse.click(buttons, b);
                    performClick();
                }
                return true;
            default:
                return true;
        }
    }

    private static float avgY(MotionEvent e) {
        float s = 0;
        for (int i = 0; i < e.getPointerCount(); i++) s += e.getY(i);
        return s / e.getPointerCount();
    }

    @Override public boolean performClick() { return super.performClick(); }
}
