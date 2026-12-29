package com.egodivergente.apkexplorer;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public final class ActionPolicy {
    private static final Pattern RISK = Pattern.compile("\\b(delete|remove|erase|clear|reset|purchase|buy|pay|subscribe|send|submit|generate|order|confirm|accept|allow|install|uninstall|logout|save|publish|upload|move|rename|create|add|import|export|download|share|edit|eliminar|borrar|vaciar|restablecer|comprar|pagar|suscribir\\w*|enviar|generar|confirmar|aceptar|permitir|instalar|desinstalar|guardar|publicar|subir|mover|renombrar|crear|anadir|agregar|importar|exportar|descargar|compartir|editar|transfer\\w*)\\b");
    /**
     * Second layer added in 0.4.0. These verbs were observed (or are likely) to change state, selection,
     * accounts or attached content even when no explicit "confirm" step follows.
     */
    private static final Pattern RISK_EXTRA = Pattern.compile("\\b(favorite|favorito|favoritos|unfavorite|like|me gusta|star|estrella|destacar|fijar|pin|upscale|escalar|mejorar|enhance|procesar|process|convertir|convert|ejecutar|run|iniciar|start|analizar|analyze|transcribir|transcribe|traducir|translate|renderizar|render|animar|animate|regenerar|regenerate|reintentar|retry|copiar|copy|pegar|paste|duplicar|duplicate|clonar|fusionar|merge|cortar|cut|recortar|trim|rotar|rotate|girar|ocultar|hide|esconder|mostrar oculto|aumentar|reducir|disminuir|incrementar|decrementar|increase|decrease|restaurar|restore|nueva|nuevo|new|conectar|connect|desconectar|disconnect|activar|desactivar|encender|apagar|habilitar|deshabilitar|turn (on|off)|switch|enable|disable|activate|deactivate|vincular|autorizar|authorize|abrir flow|abrir en|open in|nueva conversacion|nuevo chat|new chat|new conversation|cambiar|change|modificar|modify|cerrar (la )?conversacion|archivar|archive|responder|reply|respond|preguntar|ask|parar|detener|stop|interrumpir|pausar|pause|razonamiento|reasoning|temperatura|temperature|hacer (una )?foto|tomar (una )?foto|take (a )?photo|camara|camera|grabar|record|dictar|hablar|voz|voice|microfono|escanear|scan|linterna|quitar|quita|retirar|trash|papelera|bin|discard|descartar|cancel subscription|cancelar suscripcion|sign ?out|sign ?in|sign ?up|log ?out|log ?in|logout|cerrar sesion|iniciar sesion|registrar\\w*|salir|exit|mark all|select all|unselect|deselect|marcar|desmarcar|seleccionar|deseleccionar|adjuntar|attach|al agente|to agent|usar en|use in|enviar a|send to|publicar|post|comment\\w*|comentar|pedir|solicitar|request|apply|aplicar|update|actualizar|renovar|renew|top ?up|recargar|checkout|pagos?|payment|unirse|join|follow|seguir|invite|invitar|call|llamar|dial|sms|emergencia|emergency|factory|fabrica|wipe|formatear|format|permisos?|permission|grant|otorgar|bloquear|block|report|reportar|denunciar|capturar|^capture$)\\b");
    /** What hangs from a Spanish verb: "compra", "comprar", "cómpralo", "suscríbete". */
    private static final String ES_END = "r?(se|me|te|nos)?(l[aeo]s?)?";
    /**
     * Third layer added in 1.0.0: the same commitments said in other words. Buttons rarely use the infinitive
     * ("Compra ahora", "Suscríbete", "Tramitar pedido", "Try it free"), and "Yes" or "Continue" accept something that
     * cannot be judged from the label. Navigation words are left out on purpose.
     */
    private static final Pattern COMMIT = Pattern.compile("\\b("
        // Spanish: orders to the app or to the person.
        + "(compra|paga|abona|envia|reenvia|elimina|borra|vacia|confirma|acepta|instala|desinstala|guarda|publica|republica|crea|agrega|importa|exporta|descarga|edita|dona|reserva|contrata|alquila|solicita|registra|conecta|vincula|desvincula|autoriza|adjunta|actualiza|recarga|graba|escanea|duplica|descarta|restaura|bloquea|desbloquea|denuncia|reporta|aplica|modifica|cambia|ejecuta|comenta|archiva|desarchiva|llama|videollama|firma|vota|valora|puntua|silencia|sincroniza|retira|finaliza|tramita|anula|canjea|empareja|reacciona|retuitea|reinicia|restablece|suscribe|permite|anade|comparte|pide|convierte|traduce|vende|invierte|transfiere|responde|mueve|sube|sigue|renueva|une)" + ES_END
        + "|(genera|inicia|realiza)r?|suscriba(se)?|(compre|pague|envie|elimine|borre|confirme|acepte|descargue|registre|contrate|solicite)(se|l[aeo]s?)?"
        + "|suscribir\\w*|invertir|apostar|apuesta|proceder|procede|deshacer|rehacer|resetear|videollamada|llamada|bizum|donacion|de baja|dejar de|hazte|cerrar (mi |la |tu )?cuenta"
        + "|(hacer|haz|completar?|cancelar?) (.* )?(pedido|pago|compra|reserva|cita|transferencia|donacion|suscripcion|membresia|renovacion|envio|viaje|plan|cuenta|servicio|registro|prueba)"
        + "|(probar|prueba|pruebal[oa]) (.* )?(gratis|gratuit\\w*)|prueba gratuita|pasar?(te|se|me)? a (pro|premium|plus)"
        // English.
        + "|un(subscribe|follow|friend|block|mute|pin|save|star|archive|link|pair|lock|do|send|hide|share|register)"
        + "|upgrade|downgrade|donate|donation|reserve|forward|repost|retweet|withdraw|deposit|redeem|claim|hire|rent|sell|bid|bet|invest|swap|trade|vote|sync|pair|mute|redo|reboot|restart|proceed|check (in|out)|opt (in|out)|video ?call|(cancel|close) (my |the |your |this )?(booking|reservation|appointment|membership|account|plan|trip|service)"
        + "|(get|go|try|unlock|start) (.* )?(premium|pro|plus|vip|free)|free trial|book (now|a|an|the|your|this|it)|rate (us|it|this|the|app)|sign (and|document|here)"
        // The app reads Spanish and English; these only keep the worst from happening in another language.
        + "|acheter|achetez|payer|supprimer|effacer|envoyer|abonner|commander|confirmer|accepter|valider|publier|partager|telecharger|deconnecter|reserver|installer|desinstaller|enregistrer|modifier|ajouter|creer|appeler|repondre"
        + "|kaufen|bezahlen|zahlen|loschen|senden|abonnieren|bestellen|kostenpflichtig|bestatigen|akzeptieren|zustimmen|speichern|teilen|herunterladen|hochladen|abmelden|anmelden|kundigen|buchen|spenden|anrufen|hinzufugen|erstellen|andern|bearbeiten|entfernen|installieren|deinstallieren|veroffentlichen"
        + "|(acquista|cancella|invia|conferma|accetta|salva|ordina|prenota|installa|disinstalla|pubblica)(re)?|abbonati|condividi|scarica|esci|accedi|chiama|aggiungi|rimuovi|excluir|assinar|assine|salvar|sair|aceitar|doar"
        + ")\\b");
    /** Answers to a question the label does not carry: "Sí", "OK", "Continuar", "Yes, delete". */
    private static final Pattern ANSWER = Pattern.compile("^(si|yes|ok|okay|vale|agree|i agree|de acuerdo|estoy de acuerdo|acepto|book|rate|sign)([\\s.!]+\\1)*[\\s.!]*$|^(si|yes|ok|okay)\\s*,.*|^(continuar|continua|continue)\\b.*");
    /** "Ver proyectos en lista/cuadrícula": persistent layout preference, not content. */
    private static final Pattern VIEW_MODE = Pattern.compile("\\b(ver|mostrar|show|view|cambiar a)\\b.*\\b(lista|cuadricula|grid|list|tarjetas|cards|compacto|compact)\\b");
    /** "Ámbito: Global", "Modo: Medio": a control that shows its current value is a setting selector. */
    private static final Pattern SELECTOR = Pattern.compile("^[^:]{2,45}:\\s+\\S.*");
    /** "General 1 captura Actualizado: 1:26": a card that says when it changed. It opens content; it is not a setting. */
    private static final Pattern DATED = Pattern.compile("^[^:]*\\b(actualizad[oa]|ultima (actualizacion|modificacion|edicion)|modificad[oa]|editad[oa]|cread[oa]|guardad[oa]|exportad[oa]|abiert[oa]|vist[oa]|updated|last (update|change)|modified|edited|created|saved|exported|opened|viewed):\\s.*");
    private static final Pattern SENSITIVE_SETTING = Pattern.compile("\\b(wi-?fi|bluetooth|modo avion|airplane|nfc|ubicacion|location|brillo|brightness|volumen|volume|biometri\\w*|huella|fingerprint|pin|contrasena|password|clave)\\b");

    /** Reason given to controls without any text; {@link Candidate} shows it without a label. */
    static String unlabelled() { return Txt.t("sin etiqueta", "no label"); }

    public static boolean allowed(String label) { return blockReason(label) == null; }

    /** @return null when the label may be clicked, otherwise a short human reason for skipping it. */
    public static String blockReason(String label) {
        String s = Normalizer.normalize(label == null ? "" : label, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).trim();
        if (s.isEmpty()) return unlabelled();
        if (s.equals("+")) return Txt.t("acción de añadir","add action");
        if (VIEW_MODE.matcher(s).find()) return Txt.t("cambio de vista (preferencia de la app)","view change (app preference)");
        if (SELECTOR.matcher(s).matches() && !DATED.matcher(s).matches()) return Txt.t("selector de ajuste (etiqueta: valor)","setting selector (label: value)");
        if (RISK.matcher(s).find() || RISK_EXTRA.matcher(s).find() || COMMIT.matcher(s).find() || ANSWER.matcher(s).matches()) return Txt.t("acción sensible","sensitive action");
        if (SENSITIVE_SETTING.matcher(s).find()) return Txt.t("ajuste sensible","sensitive setting");
        return null;
    }
    public static String html(String s) { return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;"); }
    public static String identity(String label) {
        String s=Normalizer.normalize(label,Normalizer.Form.NFD).replaceAll("\\p{M}","").toLowerCase(Locale.ROOT).trim();
        return String.join(" ",new java.util.LinkedHashSet<>(java.util.Arrays.asList(s.split("\\s+"))));
    }
    /** Parts of a label that change by themselves between two runs: counts, times and dates. */
    private static final Pattern VOLATILE = Pattern.compile("\\S*\\d\\S*|[ap]\\.?|m\\.?|[ap]\\.?m\\.?|hoy|ayer|ahora|hace|min|h|today|yesterday|now|ago|(ene|feb|mar|abr|may|jun|jul|ago|sept?|oct|nov|dic|jan|apr|aug|dec)\\.?");
    /**
     * What stays of a label when time goes by: "General 1 captura Actualizado: 1:26 p. m." and
     * "General 2 capturas Actualizado: 26 dic" are the same control. Empty when nothing stable is left.
     */
    public static String stable(String label) {
        StringBuilder out = new StringBuilder();
        for (String w : identity(label).split("\\s+")) {
            if (w.isEmpty() || VOLATILE.matcher(w).matches()) continue;
            if (w.length() > 3 && w.endsWith("s")) w = w.substring(0, w.length() - 1);
            out.append(out.length() == 0 ? "" : " ").append(w);
        }
        return out.toString();
    }
    public static int priority(String label, boolean bottomTab) {
        String s=identity(label);
        if(bottomTab || s.matches("(inicio|home|lienzo|canvas|modelos|models|biblioteca|library|biblio|galeria|gallery|proyectos|projects|agente|agent|explorar|explore)( .*)?"))return 0;
        if(s.matches(".*(detalle del error|error details|ocultar detalle|hide details).*"))return 90;
        if(s.matches("(cancelar|cancel|cerrar|close|atras|back)( .*)?"))return 80;
        if(s.contains("ajustes")||s.contains("settings"))return 40;
        return 20;
    }

    // ---------- contract shared with the archive validator (paths and sizes of an exported ZIP) ----------
    public static final int MAX_ROUTE_STEPS = 3000;
    public static final int MAX_JSON_BYTES = 8000000;

    /**
     * A JSON file of the archive within {@link #MAX_JSON_BYTES}: without indentation when it is too large and then
     * without the optional lists, in the order given; what was left out is written in "truncated". Null when not even that is enough.
     */
    static byte[] fitting(org.json.JSONObject full, String... optional) throws org.json.JSONException {
        byte[] out = full.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (out.length > MAX_JSON_BYTES) out = full.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        List<String> left = new ArrayList<>();
        for (String key : optional) {
            if (out.length <= MAX_JSON_BYTES) break;
            if (!full.has(key)) continue;
            left.add(key);
            full.put(key, new org.json.JSONArray()).put("truncated", String.join(", ", left) + " left out to respect " + MAX_JSON_BYTES + " bytes");
            out = full.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        return out.length <= MAX_JSON_BYTES ? out : null;
    }
    private static final Pattern ENTRY = Pattern.compile("screens/[a-z0-9-]{1,60}/[0-9]{3,6}-[a-z0-9-]{1,80}\\.(png|xml|mp4)|screen-[0-9]{4,6}\\.(png|xml|mp4)");
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z][\\w]*(\\.[A-Za-z][\\w]*)+");

    public static boolean validPackage(String pkg) { return pkg != null && pkg.length() <= 255 && PACKAGE.matcher(pkg).matches(); }

    /** Screenshot/hierarchy entries the engine may put in an export; everything else in its folder is ignored. */
    public static boolean exportableEntry(String name) { return name != null && !name.contains("..") && ENTRY.matcher(name).matches(); }

    /** Checks a saved route before anything is replayed; throws with a human reason. */
    public static org.json.JSONObject parsePlan(String plan, String expectedPackage) {
        if (plan == null || plan.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_JSON_BYTES) throw new IllegalArgumentException(Txt.t("Recorrido demasiado grande","The run is too large"));
        try {
            org.json.JSONObject o = new org.json.JSONObject(plan);
            String pkg = o.getString("package");
            if (!validPackage(pkg) || (expectedPackage != null && !expectedPackage.equals(pkg))) throw new IllegalArgumentException(Txt.t("Paquete inválido","Invalid package"));
            if (o.getInt("schema") != 1) throw new IllegalArgumentException(Txt.t("Recorrido incompatible","Incompatible run"));
            if (!o.optString("mode", "explore").equals("explore")) throw new IllegalArgumentException(Txt.t("Una observación manual no tiene recorrido que repetir","A manual observation has no run to repeat"));
            Object truncated = o.opt("truncated");
            if (truncated != null && !Boolean.FALSE.equals(truncated)) throw new IllegalArgumentException(Txt.t("Recorrido truncado: no se puede repetir completo","The run was cut short: it cannot be repeated whole"));
            org.json.JSONArray steps = o.getJSONArray("steps");
            if (steps.length() == 0) throw new IllegalArgumentException(Txt.t("Recorrido vacío","Empty run"));
            if (steps.length() > MAX_ROUTE_STEPS) throw new IllegalArgumentException(Txt.t("Recorrido de más de ", "Run of more than ") + MAX_ROUTE_STEPS + Txt.t(" pasos", " steps"));
            for (int i = 0; i < steps.length(); i++) {
                org.json.JSONObject step = steps.getJSONObject(i);
                String kind = step.getString("kind");
                if (!kind.equals("back") && !kind.equals("click") && !kind.equals("restart") && !kind.equals("scroll")) throw new IllegalArgumentException(Txt.t("Acción desconocida en paso ","Unknown action at step ") + i);
                if (kind.equals("click")) { step.getString("label"); step.getString("resource_id"); step.getString("class"); }
            }
            captureSteps(o);
            return o;
        } catch (org.json.JSONException e) { throw new IllegalArgumentException(Txt.t("Recorrido incompatible","Incompatible run")); }
    }

    /**
     * How many actions had been done at each screen the reference kept, so that repeating it keeps the same ones.
     * A run without that list (saved by an older version) keeps a screen after every action.
     */
    public static java.util.TreeSet<Integer> captureSteps(org.json.JSONObject plan) {
        int last = plan.optJSONArray("steps") == null ? 0 : plan.optJSONArray("steps").length();
        java.util.TreeSet<Integer> out = new java.util.TreeSet<>();
        Object listed = plan.opt("capture_steps");
        if (listed == null) { for (int i = 0; i <= last; i++) out.add(i); return out; }
        String bad = Txt.t("Recorrido incompatible","Incompatible run");
        if (!(listed instanceof org.json.JSONArray) || ((org.json.JSONArray) listed).length() == 0) throw new IllegalArgumentException(bad);
        org.json.JSONArray list = (org.json.JSONArray) listed;
        for (int i = 0; i < list.length(); i++) {
            Object step = list.opt(i);
            if (!(step instanceof Integer) || (Integer) step < 0 || (Integer) step > last) throw new IllegalArgumentException(bad);
            out.add((Integer) step);
        }
        return out;
    }

    /** Adds to a saved route the steps at which its session kept a screen; leaves it as it is when the session does not say. */
    public static org.json.JSONObject withCaptureSteps(org.json.JSONObject plan, org.json.JSONArray states) throws org.json.JSONException {
        int last = plan.getJSONArray("steps").length();
        java.util.TreeSet<Integer> kept = new java.util.TreeSet<>();
        for (int i = 0; states != null && i < states.length(); i++) {
            org.json.JSONObject state = states.optJSONObject(i);
            Object step = state == null ? null : state.opt("route_step");
            if (step instanceof Integer && (Integer) step >= 0 && (Integer) step <= last) kept.add((Integer) step);
        }
        if (!kept.isEmpty()) plan.put("capture_steps", new org.json.JSONArray(kept));
        return plan;
    }

    // ---------- privacy ----------
    /** Text and description of password or editable nodes never leave the device. */
    public static String mask(String value, boolean password, boolean editable) {
        if (value == null || value.isEmpty()) return "";
        return password || editable ? "[oculto]" : value;
    }

    /** Areas to black out in a screenshot: every text field or password field of the audited app. */
    public static List<int[]> privateRects(List<UiNode> nodes) {
        List<int[]> out = new ArrayList<>();
        for (UiNode n : nodes) if ((n.password || n.editable) && n.width() > 0 && n.height() > 0) out.add(new int[]{n.left, n.top, n.right, n.bottom});
        return out;
    }

    // ---------- live checks before acting ----------
    /** Why the live node no longer is the control that was chosen, or null when it still may be clicked. */
    public static String revalidate(UiNode chosen, UiNode live, String livePackage, String pkg, boolean windowActive) {
        if (live == null) return Txt.t("el control desapareció","the control is gone");
        if (!pkg.equals(livePackage)) return Txt.t("el control ya no pertenece a la app","the control no longer belongs to the app");
        if (!windowActive) return Txt.t("la ventana del control ya no está activa","the window of the control is no longer active");
        if (!live.visible || !live.enabled || !live.clickable) return Txt.t("el control ya no está disponible","the control is no longer available");
        if (live.editable || live.password) return Txt.t("el control es un campo de texto","the control is a text field");
        if (!identity(live.label).equals(identity(chosen.label)) || !live.cls.equals(chosen.cls) || !nz(live.resId).equals(nz(chosen.resId))) return Txt.t("el control cambió","the control changed");
        if (!allowed(live.label)) return Txt.t("el control cambió a una acción no permitida","the control changed to an action that is not allowed");
        return null;
    }
    private static String nz(String s) { return s == null ? "" : s; }

    // ---------- manual observation of the physical display ----------
    public static final class Win {
        public static final int APPLICATION = 1, INPUT_METHOD = 2, SYSTEM = 3, ACCESSIBILITY_OVERLAY = 4;
        public String pkg = ""; public int type = APPLICATION, layer; public boolean active, focused;
        public int left, top, right, bottom;
        public Win() {}
        public Win(String pkg, int type, int layer, boolean active, int l, int t, int r, int b) { this.pkg = pkg; this.type = type; this.layer = layer; this.active = active; left = l; top = t; right = r; bottom = b; }
        long area() { return Math.max(0, right - left) * (long) Math.max(0, bottom - top); }
    }

    /** Null when the audited app is the active top app and nothing foreign covers it; otherwise why it can't be captured. */
    public static String observeBlock(List<Win> windows, String pkg) {
        Win topApp = null, ownTop = null; boolean ownActive = false;
        for (Win w : windows) {
            if (w.type == Win.APPLICATION && (topApp == null || w.layer > topApp.layer)) topApp = w;
            if (pkg.equals(w.pkg)) { ownActive |= w.active || w.focused; if (ownTop == null || w.layer > ownTop.layer) ownTop = w; }
        }
        if (ownTop == null) return Txt.t("la app objetivo no está en pantalla","the app you are inspecting is not on screen");
        if (topApp != null && !pkg.equals(topApp.pkg)) return Txt.t("otra app está delante (", "another app is in front (") + topApp.pkg + ")";
        for (Win w : windows)
            if (!pkg.equals(w.pkg) && w.layer > ownTop.layer && w.type != Win.ACCESSIBILITY_OVERLAY && overlap(w, ownTop) > 0.4 * Math.max(1, ownTop.area()))
                return Txt.t("la app está tapada por ", "the app is covered by ") + (w.pkg.isEmpty() ? Txt.t("otra ventana", "another window") : w.pkg);
        if (!ownActive) return Txt.t("la app objetivo no está activa","the app you are inspecting is not active");
        return null;
    }

    /** A floating window of this app (the capture button, its menu or its message) is on screen: it must be gone before looking. */
    public static boolean ownOverlay(List<Win> windows, String self) {
        for (Win w : windows) if (w.type != Win.APPLICATION && self.equals(w.pkg)) return true;
        return false;
    }
    /** Lowest edge of this app's floating windows, 0 when there are none. */
    public static int ownOverlayBottom(List<Win> windows, String self) {
        int bottom = 0;
        for (Win w : windows) if (w.type != Win.APPLICATION && self.equals(w.pkg)) bottom = Math.max(bottom, w.bottom);
        return bottom;
    }
    /** A floating window without content, as one that is being removed looks for a moment. Some of the system stay like that. */
    public static boolean vanishing(List<Win> windows) {
        for (Win w : windows) if (w.type == Win.SYSTEM && w.pkg.isEmpty() && w.area() > 0) return true;
        return false;
    }

    /** Foreign windows above the audited app (status bar, keyboard, heads-up notifications): blacked out in the capture. */
    public static List<int[]> foreignOverlays(List<Win> windows, String pkg) {
        int lowest = Integer.MAX_VALUE;
        for (Win w : windows) if (pkg.equals(w.pkg)) lowest = Math.min(lowest, w.layer);
        List<int[]> out = new ArrayList<>();
        for (Win w : windows) if (!pkg.equals(w.pkg) && w.layer > lowest && w.area() > 0) out.add(new int[]{w.left, w.top, w.right, w.bottom});
        return out;
    }

    /** Same windows (package, type, layer, bounds) in both looks; order does not matter. Used to reject a screenshot taken while the screen changed. */
    public static boolean sameLayout(List<Win> before, List<Win> after) {
        if (before.size() != after.size()) return false;
        List<String> x = new ArrayList<>(), y = new ArrayList<>();
        for (Win w : before) x.add(layoutKey(w));
        for (Win w : after) y.add(layoutKey(w));
        java.util.Collections.sort(x); java.util.Collections.sort(y);
        return x.equals(y);
    }
    /** What a long capture may scroll: the content of the audited app that takes most of the screen, the inner one if nested. Null if none. */
    public static UiNode scroller(List<UiNode> nodes, int w, int h) {
        UiNode best = null;
        for (UiNode n : nodes) {
            if (!n.scrollable || n.sideways || !n.visible || n.editable || n.width() < w / 2 || n.height() < h / 4) continue;
            boolean inner = best != null && n.left >= best.left && n.top >= best.top && n.right <= best.right && n.bottom <= best.bottom;
            if (best == null || (inner ? area(n) * 10 >= area(best) * 6 : area(n) > area(best))) best = n;
        }
        return best;
    }
    private static long area(UiNode n) { return n.width() * (long) n.height(); }
    /**
     * {x, from, to} of the drag that moves the content up by about half its height, never starting on a text field, a slider
     * or other content that scrolls; null when there is no such place. It stays away from the edges, which belong to the system.
     */
    public static int[] scrollDrag(List<UiNode> nodes, UiNode box, int w, int h, int clear) {
        int top = Math.max(Math.max(box.top, clear), h * 6 / 100), bottom = Math.min(box.bottom, h * 93 / 100), room = bottom - top;
        if (room < h / 6) return null;
        for (int down : new int[]{88, 80, 72}) for (int side : new int[]{50, 30, 70, 15, 85}) {
            int x = box.left + box.width() * side / 100, from = top + room * down / 100;
            boolean free = x > w / 20 && x < w - w / 20;
            for (UiNode n : nodes) if (n != box && (n.editable || n.password || n.toggleControl && n.width() < w * 3 / 4 || n.scrollable && !contains(n, box) || n.cls.endsWith("SeekBar"))
                    && x >= n.left && x < n.right && from >= n.top && from < n.bottom) { free = false; break; }
            if (free) return new int[]{x, from, from - room * 55 / 100};
        }
        return null;
    }
    private static boolean contains(UiNode a, UiNode b) { return a.left <= b.left && a.top <= b.top && a.right >= b.right && a.bottom >= b.bottom; }

    private static String layoutKey(Win w) { return w.pkg + "|" + w.type + "|" + w.layer + "|" + w.left + "," + w.top + "," + w.right + "," + w.bottom; }

    private static long overlap(Win a, Win b) {
        long w = Math.min(a.right, b.right) - Math.max(a.left, b.left), h = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top);
        return w > 0 && h > 0 ? w * h : 0;
    }
}
