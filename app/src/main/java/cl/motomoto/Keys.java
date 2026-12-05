package cl.motomoto;

import java.text.Normalizer;

/**
 * Lo que el teléfono le dice a la TV: el teléfono se presenta como un teclado + control multimedia + mouse
 * Bluetooth (perfil HID). Aquí van el descriptor (la "ficha" que lee la TV) y los códigos de cada tecla.
 */
final class Keys {
    private Keys() { }

    static final int ID_TECLADO = 1, ID_MEDIA = 2, ID_MOUSE = 3;

    /** Descriptor HID: teclado (informe 1, 8 bytes), control multimedia (informe 2, 2 bytes), mouse (informe 3, 4 bytes). */
    static final byte[] DESCRIPTOR = bytes(
            // ---- teclado
            0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, ID_TECLADO,
            0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x08, 0x81, 0x01,
            0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00,
            0xC0,
            // ---- control multimedia (consumer control): un código de 16 bits
            0x05, 0x0C, 0x09, 0x01, 0xA1, 0x01, 0x85, ID_MEDIA,
            0x15, 0x00, 0x26, 0xFF, 0x03, 0x19, 0x00, 0x2A, 0xFF, 0x03, 0x75, 0x10, 0x95, 0x01, 0x81, 0x00,
            0xC0,
            // ---- mouse: 3 botones, x, y, rueda
            0x05, 0x01, 0x09, 0x02, 0xA1, 0x01, 0x85, ID_MOUSE, 0x09, 0x01, 0xA1, 0x00,
            0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95, 0x03, 0x75, 0x01, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x05, 0x81, 0x01,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x03, 0x81, 0x06,
            0xC0, 0xC0);

    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) b[i] = (byte) v[i];
        return b;
    }

    // ---- teclas del teclado (página 0x07)
    static final int ENTER = 0x28, ESC = 0x29, BORRAR = 0x2A, TAB = 0x2B, ESPACIO = 0x2C,
            DERECHA = 0x4F, IZQUIERDA = 0x50, ABAJO = 0x51, ARRIBA = 0x52, MENU_TECLADO = 0x65;
    static final int SHIFT = 0x02; // modificador

    // ---- control multimedia (página 0x0C)
    static final int POWER = 0x30, MENU = 0x40, CANAL_MAS = 0x9C, CANAL_MENOS = 0x9D,
            ADELANTAR = 0xB3, RETROCEDER = 0xB4, SIGUIENTE = 0xB5, ANTERIOR = 0xB6, DETENER = 0xB7,
            PLAY_PAUSA = 0xCD, SILENCIO = 0xE2, VOL_MAS = 0xE9, VOL_MENOS = 0xEA,
            INICIO = 0x223, ATRAS = 0x224;

    /** Dígito 0-9 → tecla. */
    static int digit(int d) { return d == 0 ? 0x27 : 0x1E + d - 1; }

    /**
     * Letra → {modificador, tecla} según teclado estadounidense (el que suponen casi todas las TV).
     * Las tildes se quitan (á → a) y la ñ pasa a n. Devuelve null si no hay tecla.
     */
    static int[] forChar(char c) {
        if (c >= 'a' && c <= 'z') return new int[]{0, 0x04 + c - 'a'};
        if (c >= 'A' && c <= 'Z') return new int[]{SHIFT, 0x04 + c - 'A'};
        if (c >= '1' && c <= '9') return new int[]{0, 0x1E + c - '1'};
        if (c == '0') return new int[]{0, 0x27};
        switch (c) {
            case ' ': return new int[]{0, ESPACIO};
            case '\n': return new int[]{0, ENTER};
            case '\t': return new int[]{0, TAB};
            case '!': return new int[]{SHIFT, 0x1E};
            case '@': return new int[]{SHIFT, 0x1F};
            case '#': return new int[]{SHIFT, 0x20};
            case '$': return new int[]{SHIFT, 0x21};
            case '%': return new int[]{SHIFT, 0x22};
            case '^': return new int[]{SHIFT, 0x23};
            case '&': return new int[]{SHIFT, 0x24};
            case '*': return new int[]{SHIFT, 0x25};
            case '(': return new int[]{SHIFT, 0x26};
            case ')': return new int[]{SHIFT, 0x27};
            case '-': return new int[]{0, 0x2D};
            case '_': return new int[]{SHIFT, 0x2D};
            case '=': return new int[]{0, 0x2E};
            case '+': return new int[]{SHIFT, 0x2E};
            case '[': return new int[]{0, 0x2F};
            case '{': return new int[]{SHIFT, 0x2F};
            case ']': return new int[]{0, 0x30};
            case '}': return new int[]{SHIFT, 0x30};
            case '\\': return new int[]{0, 0x31};
            case '|': return new int[]{SHIFT, 0x31};
            case ';': return new int[]{0, 0x33};
            case ':': return new int[]{SHIFT, 0x33};
            case '\'': return new int[]{0, 0x34};
            case '"': return new int[]{SHIFT, 0x34};
            case '`': return new int[]{0, 0x35};
            case '~': return new int[]{SHIFT, 0x35};
            case ',': return new int[]{0, 0x36};
            case '<': return new int[]{SHIFT, 0x36};
            case '.': return new int[]{0, 0x37};
            case '>': return new int[]{SHIFT, 0x37};
            case '/': return new int[]{0, 0x38};
            case '?': return new int[]{SHIFT, 0x38};
            default:
                // á, é, ñ… → a, e, n
                String plain = Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
                if (plain.length() == 1 && plain.charAt(0) != c) return forChar(plain.charAt(0));
                return null;
        }
    }
}
