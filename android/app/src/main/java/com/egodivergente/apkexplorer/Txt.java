package com.egodivergente.apkexplorer;

import java.util.Locale;

/**
 * Bilingual text for the code that runs without the app's resources: the engine lives in Shizuku's
 * process and its rules are tested on a plain JVM. Everything drawn by the app itself uses strings.xml.
 */
final class Txt {
    private static volatile boolean spanish=isSpanish(Locale.getDefault().getLanguage());

    private Txt(){}

    private static boolean isSpanish(String language){return "es".equals(language);}

    /** The app tells the engine which language it is showing. */
    static void use(String language){spanish=isSpanish(language);}

    static String t(String es,String en){return spanish?es:en;}

    /** "1 acción", "3 acciones". */
    static String actions(int n){return n+" "+(n==1?t("acción","action"):t("acciones","actions"));}

    /** "1 captura", "3 capturas". */
    static String captures(int n){return n+" "+(n==1?t("captura","capture"):t("capturas","captures"));}
}
