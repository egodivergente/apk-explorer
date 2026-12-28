package com.egodivergente.apkexplorer;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ArchiveValidatorTest {
    @Rule public TemporaryFolder tmp=new TemporaryFolder();

    private JSONObject check(Map<String,byte[]> entries)throws Exception{return ArchiveValidator.validate(ArchiveFixtures.write(tmp.newFile(),entries));}
    private static String firstError(JSONObject r){return r.optJSONArray("errors").optString(0);}

    @Test public void acceptsEngineShapedArchiveAndReportsMetadata()throws Exception{
        JSONObject r=ArchiveValidator.validate(ArchiveFixtures.valid(tmp.newFile(),"com.example.app"));
        assertTrue(r.toString(),r.getBoolean("ok"));
        assertEquals("com.example.app",r.getString("package"));
        assertEquals("1.0",r.getString("app_version"));
        assertEquals("finished_partial",r.getString("status"));
        assertEquals("explore",r.getString("mode"));
        assertEquals(2,r.getInt("captures"));
        assertTrue(r.getBoolean("route_ok"));
        assertEquals(1,r.getInt("route_steps"));
        assertEquals(1000L,r.getLong("created_at"));
    }

    @Test public void rejectsTraversalAbsoluteBackslashAndUnknownNames(){
        for(String bad:new String[]{"../agent.json","/agent.json","screens/../agent.json","screens\\inicio\\001-a.png","screens//001-a.png","screens/./001-a.png","C:agent.json","screens/inicio/001-a.png/","extra.bin","screens/inicio/001-a.PNG","agent.json\u0000"})
            assertFalse(bad,ArchiveValidator.safeName(bad));
        assertTrue(ArchiveValidator.safeName("screens/inicio/001-pantalla.png"));
        assertTrue(ArchiveValidator.safeName("screen-0001.xml"));
        assertTrue(ArchiveValidator.safeName("screens/"+"s".repeat(60)+"/0001-"+"t".repeat(80)+".png"));
        for(String n:new String[]{"screens/inicio/001-pantalla.png","screens/"+"s".repeat(60)+"/0001-"+"t".repeat(80)+".xml","screen-0001.png"})
            assertEquals(n,ActionPolicy.exportableEntry(n),ArchiveValidator.safeName(n));
    }

    @Test public void rejectsZipWithTraversalEntry()throws Exception{
        Map<String,byte[]> e=ArchiveFixtures.entries(ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray().put(ArchiveFixtures.click("A")),0));
        e.put("../evil.png",ArchiveFixtures.PNG);
        JSONObject r=check(e);
        assertFalse(r.getBoolean("ok"));
        assertTrue(firstError(r),firstError(r).startsWith("Ruta no admitida"));
    }

    @Test public void rejectsCaseAmbiguousNames()throws Exception{
        Map<String,byte[]> e=ArchiveFixtures.entries(ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray().put(ArchiveFixtures.click("A")),0));
        e.put("REPORT.md","a".getBytes());e.put("report.md","b".getBytes());
        assertFalse(check(e).getBoolean("ok"));
    }

    @Test public void rejectsCorruptedCrc()throws Exception{
        File f=ArchiveFixtures.writeStored(tmp.newFile(),ArchiveFixtures.entries(ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray().put(ArchiveFixtures.click("A")),0)));
        assertTrue(ArchiveValidator.validate(f).getBoolean("ok"));
        byte[] bytes=Files.readAllBytes(f.toPath());
        int at=indexOf(bytes,"<hierarchy/>".getBytes());
        assertTrue(at>0);
        bytes[at+1]='X';
        Files.write(f.toPath(),bytes);
        JSONObject r=ArchiveValidator.validate(f);
        assertFalse(r.getBoolean("ok"));
        assertTrue(firstError(r),firstError(r).startsWith("CRC incorrecto"));
    }

    @Test public void rejectsMissingAgentWrongSchemaAndBadPackage()throws Exception{
        Map<String,byte[]> e=ArchiveFixtures.entries(ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray().put(ArchiveFixtures.click("A")),0));
        e.remove("agent.json");
        assertEquals("Falta agent.json.",firstError(check(e)));
        JSONObject agent=ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray().put(ArchiveFixtures.click("A")),0).put("schema",1);
        assertFalse(check(ArchiveFixtures.entries(agent)).getBoolean("ok"));
        agent=ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray().put(ArchiveFixtures.click("A")),0).put("package","../x");
        assertFalse(check(ArchiveFixtures.entries(agent)).getBoolean("ok"));
    }

    @Test public void rejectsEmptyStatesAndMissingImages()throws Exception{
        assertFalse(check(ArchiveFixtures.entries(ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray().put(ArchiveFixtures.click("A"))))).getBoolean("ok"));
        Map<String,byte[]> e=ArchiveFixtures.entries(ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray().put(ArchiveFixtures.click("A")),0));
        e.remove("screens/inicio/001-pantalla-1.png");
        assertFalse(check(e).getBoolean("ok"));
    }

    @Test public void errorStatusWithEvidenceIsKeptButNotRepeatable()throws Exception{
        JSONObject r=check(ArchiveFixtures.entries(ArchiveFixtures.agent("com.example.app","error",new JSONArray().put(ArchiveFixtures.click("A")),0)));
        assertTrue(r.toString(),r.getBoolean("ok"));
        assertFalse(r.getBoolean("route_ok"));
        assertTrue(r.getJSONArray("warnings").length()>0);
    }

    @Test public void rejectsOversizedJsonEntry()throws Exception{
        Map<String,byte[]> e=ArchiveFixtures.entries(ArchiveFixtures.agent("com.example.app","finished_partial",new JSONArray().put(ArchiveFixtures.click("A")),0));
        e.put("exploration.json",new byte[(int)ArchiveValidator.MAX_JSON_BYTES+1]);
        assertFalse(check(e).getBoolean("ok"));
    }

    @Test public void observeArchiveIsValidButHasNoRoute()throws Exception{
        JSONObject agent=ArchiveFixtures.agent("com.example.app","observed",new JSONArray(),0,0).put("mode","observe");
        JSONObject r=check(ArchiveFixtures.entries(agent));
        assertTrue(r.toString(),r.getBoolean("ok"));
        assertEquals("observe",r.getString("mode"));
        assertFalse(r.getBoolean("route_ok"));
    }

    @Test public void routeLimits()throws Exception{
        JSONArray steps=new JSONArray();
        for(int i=0;i<ArchiveValidator.MAX_ROUTE_STEPS;i++)steps.put(new JSONObject().put("kind","back"));
        JSONObject ok=ArchiveValidator.validateRoute(ArchiveFixtures.route("com.example.app",steps).toString());
        assertTrue(ok.toString(),ok.getBoolean("ok"));
        assertEquals(ArchiveValidator.MAX_ROUTE_STEPS,ok.getInt("steps"));
        steps.put(new JSONObject().put("kind","back"));
        assertFalse(ArchiveValidator.validateRoute(ArchiveFixtures.route("com.example.app",steps).toString()).getBoolean("ok"));
        assertFalse(ArchiveValidator.validateRoute(ArchiveFixtures.route("com.example.app",new JSONArray()).toString()).getBoolean("ok"));
        StringBuilder big=new StringBuilder("{\"schema\":1,\"package\":\"com.example.app\",\"pad\":\"");
        while(big.length()<=ArchiveValidator.MAX_JSON_BYTES)big.append('x');
        assertFalse(ArchiveValidator.validateRoute(big.append("\",\"steps\":[{\"kind\":\"back\"}]}").toString()).getBoolean("ok"));
    }

    @Test public void routeRejectsUnknownKindsIncompleteSelectorsObserveAndBadSchema()throws Exception{
        assertFalse(ArchiveValidator.validateRoute(ArchiveFixtures.route("com.example.app",new JSONArray().put(new JSONObject().put("kind","type"))).toString()).getBoolean("ok"));
        assertFalse(ArchiveValidator.validateRoute(ArchiveFixtures.route("com.example.app",new JSONArray().put(new JSONObject().put("kind","click").put("label","A"))).toString()).getBoolean("ok"));
        assertFalse(ArchiveValidator.validateRoute(ArchiveFixtures.route("com.example.app",new JSONArray().put(new JSONObject().put("kind","back"))).put("mode","observe").toString()).getBoolean("ok"));
        assertFalse(ArchiveValidator.validateRoute(ArchiveFixtures.route("com.example.app",new JSONArray().put(new JSONObject().put("kind","back"))).put("schema",2).toString()).getBoolean("ok"));
        assertFalse(ArchiveValidator.validateRoute(ArchiveFixtures.route("sin-punto",new JSONArray().put(new JSONObject().put("kind","back"))).toString()).getBoolean("ok"));
        assertFalse(ArchiveValidator.validateRoute("no json").getBoolean("ok"));
        assertFalse(ArchiveValidator.validateRoute(null).getBoolean("ok"));
        JSONObject ok=ArchiveValidator.validateRoute(ArchiveFixtures.route("com.example.app",new JSONArray().put(ArchiveFixtures.click("A")).put(new JSONObject().put("kind","scroll")).put(new JSONObject().put("kind","restart"))).toString());
        assertTrue(ok.toString(),ok.getBoolean("ok"));
    }

    private static JSONArray backs(int n)throws JSONException{JSONArray a=new JSONArray();for(int i=0;i<n;i++)a.put(new JSONObject().put("kind","back"));return a;}

    /** Shaped like Engine.generated() after a resumed session whose route grew to 230 steps. */
    private static JSONObject longSession(boolean marker,Integer total,int... routeSteps)throws JSONException{
        JSONObject agent=ArchiveFixtures.agent("com.example.app","finished_partial",backs(ArchiveValidator.LEGACY_ROUTE_STEPS),routeSteps).put("route_truncated",true);
        if(total!=null)agent.put("route_total_steps",total);
        if(marker)agent.getJSONObject("route").put("truncated",true).put("total_steps",total);
        return agent;
    }

    @Test public void resumedLongSessionKeepsRealStepsButRouteIsNotRepeatable()throws Exception{
        JSONObject r=check(ArchiveFixtures.entries(longSession(true,230,0,160,229)));
        assertTrue(r.toString(),r.getBoolean("ok"));
        assertEquals(3,r.getInt("captures"));
        assertTrue(r.getBoolean("has_route"));
        assertFalse(r.getBoolean("route_ok"));
        assertTrue(r.getBoolean("route_truncated"));
        assertEquals(230,r.getInt("route_total_steps"));
        assertTrue(r.getJSONArray("warnings").toString(),r.getJSONArray("warnings").toString().contains("truncado"));
    }

    @Test public void legacyTruncatedArchiveWithoutMarkerIsAcceptedButNotRepeatable()throws Exception{
        JSONObject r=check(ArchiveFixtures.entries(longSession(false,null,0,170)));
        assertTrue(r.toString(),r.getBoolean("ok"));
        assertFalse(r.getBoolean("route_ok"));
        assertTrue(r.getBoolean("route_truncated"));
        assertTrue(r.getJSONArray("warnings").toString().contains("truncado"));
    }

    @Test public void routeStepsBeyondTheRealTotalOrWithoutTruncationAreRejected()throws Exception{
        assertFalse(check(ArchiveFixtures.entries(longSession(true,230,0,231))).getBoolean("ok"));
        assertFalse(check(ArchiveFixtures.entries(ArchiveFixtures.agent("com.example.app","finished_partial",backs(3),0,4))).getBoolean("ok"));
        JSONObject incoherent=ArchiveFixtures.agent("com.example.app","finished_partial",backs(3),0).put("route_total_steps",200);
        assertFalse(check(ArchiveFixtures.entries(incoherent)).getBoolean("ok"));
        JSONObject shortTotal=ArchiveFixtures.agent("com.example.app","finished_partial",backs(3),0,3).put("route_total_steps",3).put("route_truncated",false);
        JSONObject ok=check(ArchiveFixtures.entries(shortTotal));
        assertTrue(ok.toString(),ok.getBoolean("route_ok"));
    }

    @Test public void truncatedRouteFileCannotBeReplayed()throws Exception{
        JSONObject route=ArchiveFixtures.route("com.example.app",backs(ArchiveValidator.LEGACY_ROUTE_STEPS)).put("truncated",true).put("total_steps",230);
        JSONObject r=ArchiveValidator.validateRoute(route.toString());
        assertFalse(r.getBoolean("ok"));
        assertTrue(r.getBoolean("truncated"));
        assertTrue(r.getJSONArray("errors").optString(0),r.getJSONArray("errors").optString(0).contains("160 de 230"));
    }

    private static int indexOf(byte[] data,byte[] needle){
        outer:for(int i=0;i+needle.length<=data.length;i++){for(int j=0;j<needle.length;j++)if(data[i+j]!=needle[j])continue outer;return i;}
        return -1;
    }
}
