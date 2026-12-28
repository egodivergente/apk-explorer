package com.egodivergente.apkexplorer;

/** The maximum of captures an automatic run may keep, as a person writes it. Any whole number from 1 up; nothing is trimmed in silence. */
final class CaptureLimit {
    static final int INITIAL = 12;
    private CaptureLimit() { }

    /** Why it is not a valid maximum, or "" when it is. */
    static String problem(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return Txt.t("Escribe cuántas capturas quieres guardar.", "Enter how many captures to keep.");
        if (t.matches("[+-]?\\d*[.,]\\d*")) return Txt.t("Tiene que ser un número entero, sin decimales.", "It must be a whole number, without decimals.");
        if (!t.matches("[+-]?\\d+")) return Txt.t("Escribe solo números.", "Enter numbers only.");
        java.math.BigInteger n = new java.math.BigInteger(t.startsWith("+") ? t.substring(1) : t);
        if (n.signum() <= 0) return Txt.t("Tiene que ser 1 o más.", "It must be 1 or more.");
        if (n.bitLength() > 31) return Txt.t("Ese número es demasiado grande.", "That number is too large.");
        return "";
    }
    /** The number written, once {@link #problem} has nothing to say. */
    static int value(String text) {
        String why = problem(text);
        if (!why.isEmpty()) throw new IllegalArgumentException(why);
        return Integer.parseInt(text.trim());
    }
    /** Resuming goes on up to a total, so it has to be more than what the session already holds. */
    static String problem(String text, int already) {
        String why = problem(text);
        if (!why.isEmpty() || already <= 0 || value(text) > already) return why;
        return Txt.t("La sesión ya tiene " + already + ". Escribe un total mayor.", "The session already has " + already + ". Enter a larger total.");
    }
    static int stored(int value) { return value >= 1 ? value : INITIAL; }
}
