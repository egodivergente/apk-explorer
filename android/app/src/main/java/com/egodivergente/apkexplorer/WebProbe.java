package com.egodivergente.apkexplorer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/**
 * Asks the web content of an app about itself through the inspection door that the app opened (setWebContentsDebuggingEnabled).
 * When it did not open it there is nothing to ask, and it is never forced. One read-only expression per page: times, how many
 * resources and how many elements lack a text. Neither addresses beyond the host nor any content of the page are read.
 */
final class WebProbe {
    /** Each call is a new connection to the same door. */
    interface Door { Closeable open() throws IOException; InputStream in(Closeable c) throws IOException; OutputStream out(Closeable c) throws IOException; }
    private static final int PAGES = 3, MOST = 1024 * 1024;
    static final String ASK = "(()=>{const n=performance.getEntriesByType('navigation')[0]||{},r=performance.getEntriesByType('resource'),p=performance.getEntriesByType('paint').find(x=>x.name=='first-contentful-paint'),d=document,q=s=>[...d.querySelectorAll(s)];"
        + "return JSON.stringify({host:location.hostname,ready:d.readyState,load_ms:n.loadEventEnd||0,dom_ms:n.domContentLoadedEventEnd||0,first_byte_ms:n.responseStart||0,first_paint_ms:p?p.startTime:0,resources:r.length,"
        + "failed_images:q('img').filter(i=>i.complete&&!i.naturalWidth&&i.getAttribute('src')).length,images_without_alt:q('img:not([alt])').length,"
        + "inputs_without_label:q('input:not([type=hidden]),select,textarea').filter(e=>!(e.labels&&e.labels.length)&&!e.getAttribute('aria-label')&&!e.getAttribute('aria-labelledby')&&!e.title).length,"
        + "lang:!!d.documentElement.lang,viewport:!!d.querySelector('meta[name=viewport]'),slowest_ms:r.reduce((a,x)=>Math.max(a,x.duration),0),transfer_kb:r.reduce((a,x)=>a+(x.transferSize||0),n.transferSize||0)/1024})})()";
    private static final String[] TIMES = {"load_ms", "dom_ms", "first_byte_ms", "first_paint_ms", "slowest_ms"}, COUNTS = {"resources", "failed_images", "images_without_alt", "inputs_without_label", "transfer_kb"};

    private WebProbe() { }

    static JSONArray pages(Door door) throws IOException {
        JSONArray out = new JSONArray();
        try {
            JSONArray all;
            try (Closeable c = door.open()) {
                send(door.out(c), "GET /json/list HTTP/1.1\r\nHost: localhost\r\n\r\n");
                all = new JSONArray(body(new BufferedInputStream(door.in(c))));
            }
            for (int i = 0; i < all.length() && out.length() < PAGES; i++) {
                JSONObject p = all.optJSONObject(i);
                String url = p == null ? "" : p.optString("webSocketDebuggerUrl"); int at = url.indexOf("/devtools/");
                if (at < 0 || !p.optString("type").equals("page")) continue;
                try (Closeable c = door.open()) { JSONObject o = ask(new BufferedInputStream(door.in(c)), door.out(c), url.substring(at)); if (o != null) out.put(o); }
            }
        } catch (JSONException e) { throw new IOException(e); }
        return out;
    }
    private static void send(OutputStream o, String s) throws IOException { o.write(s.getBytes(StandardCharsets.UTF_8)); o.flush(); }
    private static String line(InputStream in) throws IOException {
        StringBuilder s = new StringBuilder(); int c;
        while ((c = in.read()) != '\n') { if (c < 0) throw new EOFException(); if (c != '\r') s.append((char) c); if (s.length() > 8192) throw new IOException("line"); }
        return s.toString();
    }
    private static String body(InputStream in) throws IOException {
        if (!line(in).contains(" 200")) throw new IOException("status");
        int n = -1; String l;
        while (!(l = line(in)).isEmpty()) if (l.toLowerCase(Locale.ROOT).startsWith("content-length:")) n = Integer.parseInt(l.substring(15).trim());
        if (n < 0 || n > MOST) throw new IOException("length");
        return new String(whole(in, n), StandardCharsets.UTF_8);
    }
    private static byte[] whole(InputStream in, int n) throws IOException { byte[] b = in.readNBytes(n); if (b.length < n) throw new EOFException(); return b; }

    private static JSONObject ask(InputStream in, OutputStream out, String path) throws IOException, JSONException {
        if (!path.matches("/devtools/[\\w./-]{1,200}")) return null;
        byte[] key = new byte[16]; new Random().nextBytes(key);
        send(out, "GET " + path + " HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: " + Base64.getEncoder().encodeToString(key) + "\r\nSec-WebSocket-Version: 13\r\n\r\n");
        if (!line(in).contains(" 101")) return null;
        while (!line(in).isEmpty()) { }
        frame(out, new JSONObject().put("id", 1).put("method", "Runtime.evaluate").put("params", new JSONObject().put("expression", ASK).put("returnByValue", true).put("silent", true)).toString().getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        for (int i = 0; i < 200; i++) {
            int a = in.read(), b = in.read();
            if (a < 0 || b < 0) return null;
            long n = b & 127;
            if (n == 126) n = in.read() << 8 | in.read(); else if (n == 127) { n = 0; for (int k = 0; k < 8; k++) n = n << 8 | in.read(); }
            if (n < 0 || n + text.size() > MOST) return null;
            byte[] d = whole(in, (int) n); int op = a & 15;
            if (op == 8) return null;
            if (op > 2) continue;
            text.write(d);
            if ((a & 128) == 0) continue;
            JSONObject o = new JSONObject(text.toString("UTF-8")); text.reset();
            if (o.optInt("id") != 1) continue;
            JSONObject r = o.optJSONObject("result"), v = r == null ? null : r.optJSONObject("result");
            return v == null ? null : tidy(new JSONObject(v.optString("value")));
        }
        return null;
    }
    private static void frame(OutputStream out, byte[] d) throws IOException {
        ByteArrayOutputStream f = new ByteArrayOutputStream(); byte[] mask = new byte[4]; new Random().nextBytes(mask);
        f.write(0x81);
        if (d.length < 126) f.write(128 | d.length); else { f.write(128 | 126); f.write(d.length >> 8); f.write(d.length); }
        f.write(mask);
        for (int i = 0; i < d.length; i++) f.write(d[i] ^ mask[i % 4]);
        out.write(f.toByteArray()); out.flush();
    }
    private static JSONObject tidy(JSONObject v) {
        String host = v.optString("host"), ready = v.optString("ready");
        JSONObject o = AuditFiles.of("host", host.matches("[A-Za-z0-9.-]{1,120}") ? host : "local");
        if (ready.matches("[a-z]{1,20}")) AuditFiles.put(o, "ready", ready);
        for (String k : TIMES) if (v.optDouble(k, 0) > 0) AuditFiles.put(o, k, Math.round(v.optDouble(k)));
        for (String k : COUNTS) AuditFiles.put(o, k, Math.max(0, Math.round(v.optDouble(k, 0))));
        return AuditFiles.put(o, "lang", v.optBoolean("lang"), "viewport", v.optBoolean("viewport"));
    }
}
