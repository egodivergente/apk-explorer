package com.egodivergente.apkexplorer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class ScreenTreeTest {
    private static final String XML = "<?xml version='1.0' encoding='UTF-8' ?><hierarchy display-id=\"7\">"
            + "<node text=\"\" content-desc=\"\" class=\"android.widget.FrameLayout\" resource-id=\"\" clickable=\"false\" scrollable=\"false\" enabled=\"true\" window=\"0\" bounds=\"[0,0][1080,2400]\">"
            + "<node text=\"Ajustes\" content-desc=\"\" class=\"android.widget.TextView\" resource-id=\"\" clickable=\"false\" window=\"0\" bounds=\"[48,96][600,180]\"/>"
            + "<node text=\"\" content-desc=\"\" class=\"android.widget.LinearLayout\" resource-id=\"com.me:id/row\" clickable=\"true\" checkable=\"true\" checked=\"true\" window=\"0\" bounds=\"[0,200][1080,344]\">"
            + "<node text=\"Modo oscuro\" content-desc=\"\" class=\"android.widget.TextView\" clickable=\"false\" window=\"0\" bounds=\"[48,220][700,280]\"/>"
            + "<node text=\"\" content-desc=\"Interruptor\" class=\"android.widget.Switch\" clickable=\"false\" window=\"0\" bounds=\"[900,230][1032,314]\"/>"
            + "</node>"
            + "<node text=\"[oculto]\" content-desc=\"[oculto]\" class=\"android.widget.EditText\" resource-id=\"com.me:id/name\" clickable=\"true\" enabled=\"false\" window=\"0\" bounds=\"[48,400][1032,544]\"/>"
            + "<node text=\"\" content-desc=\"Lista\" class=\"androidx.recyclerview.widget.RecyclerView\" scrollable=\"true\" clickable=\"false\" window=\"0\" bounds=\"[0,600][1080,2400]\"/>"
            + "<node text=\"Hoja\" content-desc=\"Hoja inferior\" class=\"android.widget.TextView\" clickable=\"false\" window=\"1\" bounds=\"[0,2000][1080,2100]\"/>"
            + "</node></hierarchy>";

    private static int[] ints(JSONArray a) throws Exception {
        int[] out = new int[a.length()];
        for (int i = 0; i < out.length; i++) out[i] = a.getInt(i);
        return out;
    }

    @Test public void controlsCarryLabelsBoundsAndDp() throws Exception {
        JSONObject t = ScreenTree.summary(XML, 480, 100);
        assertEquals(480, t.getInt("density_dpi"));
        assertEquals(8, t.getInt("nodes"));
        assertFalse(t.getBoolean("truncated"));
        JSONArray controls = t.getJSONArray("controls");
        assertEquals(3, controls.length());
        JSONObject row = controls.getJSONObject(0);
        assertEquals("Modo oscuro Interruptor", row.getString("label"));
        assertEquals("LinearLayout", row.getString("class"));
        assertEquals("com.me:id/row", row.getString("id"));
        assertTrue(row.getBoolean("checked"));
        assertTrue(row.getBoolean("checkable"));
        assertArrayEquals(new int[]{0, 200, 1080, 344}, ints(row.getJSONArray("bounds")));
        assertArrayEquals(new int[]{360, 48}, ints(row.getJSONArray("size_dp")));
        assertFalse(row.has("window"));
    }

    @Test public void maskedFieldsStayMasked() throws Exception {
        JSONObject field = ScreenTree.summary(XML, 480, 100).getJSONArray("controls").getJSONObject(1);
        assertEquals("[oculto]", field.getString("label"));
        assertFalse(field.has("description"));
        assertFalse(field.getBoolean("enabled"));
        assertFalse(ScreenTree.summary(XML, 480, 100).toString().contains("Vidal"));
    }

    @Test public void scrollableContainersAreListed() throws Exception {
        JSONObject list = ScreenTree.summary(XML, 480, 100).getJSONArray("controls").getJSONObject(2);
        assertTrue(list.getBoolean("scrollable"));
        assertEquals("Lista", list.getString("label"));
        assertEquals("RecyclerView", list.getString("class"));
    }

    @Test public void textsOutsideControlsOnlyOnce() throws Exception {
        JSONArray texts = ScreenTree.summary(XML, 480, 100).getJSONArray("texts");
        assertEquals(2, texts.length());
        assertEquals("Ajustes", texts.getJSONObject(0).getString("text"));
        JSONObject sheet = texts.getJSONObject(1);
        assertEquals("Hoja", sheet.getString("text"));
        assertEquals("Hoja inferior", sheet.getString("description"));
        assertEquals(1, sheet.getInt("window"));
    }

    @Test public void limitTruncates() throws Exception {
        JSONObject t = ScreenTree.summary(XML, 480, 2);
        assertTrue(t.getBoolean("truncated"));
        assertEquals(2, t.getJSONArray("controls").length() + t.getJSONArray("texts").length());
    }

    @Test public void unknownDensityFallsBackTo320() throws Exception {
        JSONObject row = ScreenTree.summary(XML, 0, 100).getJSONArray("controls").getJSONObject(0);
        assertArrayEquals(new int[]{540, 72}, ints(row.getJSONArray("size_dp")));
    }

    @Test public void doctypeIsRefused() throws Exception {
        String evil = "<?xml version=\"1.0\"?><!DOCTYPE h [<!ENTITY x SYSTEM \"file:///etc/hosts\">]><hierarchy><node text=\"&x;\" clickable=\"true\" bounds=\"[0,0][1,1]\"/></hierarchy>";
        try { ScreenTree.summary(evil, 480, 10); fail(); } catch (Exception expected) { }
    }

    @Test public void badBoundsAndWindowAreIgnored() throws Exception {
        JSONObject c = ScreenTree.summary("<hierarchy><node text=\"Ok\" clickable=\"true\" window=\"x\" bounds=\"nope\"/></hierarchy>", 480, 10)
                .getJSONArray("controls").getJSONObject(0);
        assertEquals("Ok", c.getString("label"));
        assertFalse(c.has("bounds"));
        assertFalse(c.has("window"));
        assertNull(ScreenTree.bounds(null));
        assertArrayEquals(new int[]{-5, 0, 10, 20}, ScreenTree.bounds("[-5,0][10,20]"));
    }
}
