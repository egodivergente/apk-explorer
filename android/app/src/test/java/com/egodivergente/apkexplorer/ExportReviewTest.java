package com.egodivergente.apkexplorer;

import static org.junit.Assert.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

public class ExportReviewTest {
    @Rule public TemporaryFolder tmp=new TemporaryFolder();

    private static final String[] IMAGES={"screens/inicio/001-mi-cuenta.png","screens/inicio/002-ajustes.png","screens/perfil/003-ana-perez.png"};

    static byte[] png(int w,int h,int fill){
        byte[] b=new byte[64];
        byte[] head={(byte)0x89,'P','N','G',0x0d,0x0a,0x1a,0x0a,0,0,0,13,'I','H','D','R'};
        System.arraycopy(head,0,b,0,head.length);
        b[16]=(byte)(w>>>24);b[17]=(byte)(w>>>16);b[18]=(byte)(w>>>8);b[19]=(byte)w;
        b[20]=(byte)(h>>>24);b[21]=(byte)(h>>>16);b[22]=(byte)(h>>>8);b[23]=(byte)h;
        Arrays.fill(b,24,b.length,(byte)fill);
        return b;
    }

    static String xml(String text){return "<hierarchy><node text=\""+text+"\" content-desc=\"\" class=\"android.widget.TextView\" clickable=\"false\"/></hierarchy>";}

    private JSONObject route()throws Exception{
        JSONArray steps=new JSONArray().put(new JSONObject().put("kind","click").put("label","Mi cuenta").put("resource_id","id/acc").put("class","Button")).put(new JSONObject().put("kind","back"));
        return new JSONObject().put("schema",1).put("package","com.example.app").put("steps",steps);
    }

    private File source(JSONObject routeOverride,String[] images,byte[][] pngs)throws Exception{
        File f=tmp.newFile();
        JSONArray states=new JSONArray();
        try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(f))){
            for(int i=0;i<images.length;i++){
                String xmlName=images[i].replace(".png",".xml");
                states.put(new JSONObject().put("image",images[i]).put("xml",xmlName).put("route_step",i).put("title","TITULO-SECRETO-"+i).put("section","inicio").put("route",new JSONArray().put("RUTA-SECRETA")));
                put(z,images[i],pngs!=null?pngs[i]:png(720,1600,i+1));
                put(z,xmlName,xml("XML-SECRETO-"+i).getBytes(StandardCharsets.UTF_8));
            }
            JSONObject r=routeOverride==null?route():routeOverride;
            JSONObject agent=new JSONObject().put("schema",2).put("package","com.example.app").put("app_version","1.2.3").put("status","finished_partial")
                .put("mode","native_virtual_display").put("coverage_complete",true).put("route",r).put("states",states)
                .put("events",new JSONArray().put(new JSONObject().put("message","EVENTO-SECRETO")))
                .put("error","ERROR-SECRETO").put("stop_reason","completo")
                .put("environment",new JSONObject().put("width",720).put("height",1600).put("density_dpi",320).put("sdk",35).put("model","SM-S938B").put("locale","es-ES").put("font_scale","1.0").put("extra","ENV-SECRETO"));
            put(z,"agent.json",agent.toString().getBytes(StandardCharsets.UTF_8));
            put(z,"route.json",r.toString().getBytes(StandardCharsets.UTF_8));
            put(z,"REPORT.md","REPORT-SECRETO".getBytes(StandardCharsets.UTF_8));
            put(z,"exploration.json","{\"x\":\"EXPLORATION-SECRETO\"}".getBytes(StandardCharsets.UTF_8));
            put(z,"index.html","INDEX-SECRETO".getBytes(StandardCharsets.UTF_8));
        }
        return f;
    }

    private static Set<String> keys(JSONObject o){Set<String> out=new TreeSet<>();for(Iterator<String> it=o.keys();it.hasNext();)out.add(it.next());return out;}

    private static void put(ZipOutputStream z,String name,byte[] b)throws IOException{z.putNextEntry(new ZipEntry(name));z.write(b);z.closeEntry();}

    private static Map<String,byte[]> entries(File f)throws IOException{
        Map<String,byte[]> out=new TreeMap<>();
        try(ZipFile z=new ZipFile(f)){Enumeration<? extends ZipEntry> e=z.entries();while(e.hasMoreElements()){ZipEntry x=e.nextElement();try(InputStream in=z.getInputStream(x)){out.put(x.getName(),in.readAllBytes());}}}
        return out;
    }

    private Map<String,byte[]> export(File src,boolean[] selected,boolean technical)throws Exception{
        File out=tmp.newFile();
        try(ZipFile z=new ZipFile(src)){ExportReview.write(z,ExportReview.inspect(z),selected,technical,out);}
        return entries(out);
    }

    private static String all(Map<String,byte[]> m){StringBuilder b=new StringBuilder();for(Map.Entry<String,byte[]> e:m.entrySet())b.append(e.getKey()).append('\n').append(new String(e.getValue(),StandardCharsets.ISO_8859_1));return b.toString();}

    private static void assertNoLeak(String text){
        for(String s:new String[]{"SECRETO","mi-cuenta","ana-perez","screens/","Mi cuenta"})assertFalse("leaked "+s,text.contains(s));
    }

    @Test public void defaultExportHasOnlySelectedImagesAndMinimalAgent()throws Exception{
        Map<String,byte[]> out=export(source(null,IMAGES,null),new boolean[]{true,true,true},false);
        assertEquals(new TreeSet<>(Arrays.asList("agent.json","screen-0001.png","screen-0002.png","screen-0003.png")),out.keySet());
        assertArrayEquals(png(720,1600,2),out.get("screen-0002.png"));
        JSONObject agent=new JSONObject(new String(out.get("agent.json"),StandardCharsets.UTF_8));
        assertEquals(new TreeSet<>(Arrays.asList("schema","package","app_version","status","environment","states","coverage_complete","export_reviewed","mode")),keys(agent));
        assertEquals(2,agent.getInt("schema"));
        assertFalse(agent.getBoolean("coverage_complete"));
        assertTrue(agent.getBoolean("export_reviewed"));
        assertEquals(Collections.singleton("image"),keys(agent.getJSONArray("states").getJSONObject(0)));
        assertEquals(new TreeSet<>(Arrays.asList("width","height","density_dpi","sdk","model","locale","font_scale")),keys(agent.getJSONObject("environment")));
        assertNoLeak(all(out));
    }

    @Test public void partialTechnicalExportKeepsOnlySelectedTreesAndNoRoute()throws Exception{
        Map<String,byte[]> out=export(source(null,IMAGES,null),new boolean[]{true,false,true},true);
        assertEquals(new TreeSet<>(Arrays.asList("REPORT.md","agent.json","screen-0001.png","screen-0001.xml","screen-0002.png","screen-0002.xml")),out.keySet());
        assertArrayEquals(png(720,1600,3),out.get("screen-0002.png"));
        String text=all(out);
        assertTrue(text.contains("XML-SECRETO-0"));
        assertTrue(text.contains("XML-SECRETO-2"));
        assertFalse(text.contains("XML-SECRETO-1"));
        JSONObject agent=new JSONObject(new String(out.get("agent.json"),StandardCharsets.UTF_8));
        assertFalse(agent.has("route"));
        assertFalse(agent.getJSONArray("states").getJSONObject(0).has("route_step"));
        String rest=text.replace("XML-SECRETO-0","").replace("XML-SECRETO-2","");
        assertNoLeak(rest);
    }

    @Test public void fullTechnicalExportCarriesVerifiedRouteForComparison()throws Exception{
        Map<String,byte[]> out=export(source(null,IMAGES,null),new boolean[]{true,true,true},true);
        assertTrue(out.containsKey("route.json"));
        assertTrue(out.containsKey("screen-0003.xml"));
        JSONObject agent=new JSONObject(new String(out.get("agent.json"),StandardCharsets.UTF_8));
        assertEquals(2,agent.getJSONObject("route").getJSONArray("steps").length());
        assertEquals(2,agent.getJSONArray("states").getJSONObject(2).getInt("route_step"));
        assertEquals("screen-0003.xml",agent.getJSONArray("states").getJSONObject(2).getString("xml"));
        assertFalse(all(out).contains("EVENTO-SECRETO"));
        assertFalse(all(out).contains("TITULO-SECRETO"));
        assertFalse(all(out).contains("REPORT-SECRETO"));
    }

    @Test public void unverifiableRouteIsDroppedEvenWithFullSelection()throws Exception{
        JSONObject bad=new JSONObject().put("schema",1).put("package","com.other").put("steps",new JSONArray().put(new JSONObject().put("kind","back")));
        Map<String,byte[]> out=export(source(bad,IMAGES,null),new boolean[]{true,true,true},true);
        assertFalse(out.containsKey("route.json"));
        assertFalse(new JSONObject(new String(out.get("agent.json"),StandardCharsets.UTF_8)).has("route"));
    }

    @Test public void unsafeOrInvalidSourcesAreRejected()throws Exception{
        for(String name:new String[]{"../evil.png","/abs.png","screens/Inicio/001-x.png","screens/a/../001-x.png","shot.png"}){
            File f=source(null,new String[]{name},null);
            try(ZipFile z=new ZipFile(f)){ExportReview.inspect(z);fail("accepted "+name);}catch(IOException expected){}
        }
        File notPng=source(null,new String[]{IMAGES[0]},new byte[][]{"no es png pero ocupa más de veinticuatro bytes".getBytes(StandardCharsets.UTF_8)});
        try(ZipFile z=new ZipFile(notPng)){ExportReview.inspect(z);fail();}catch(IOException expected){}
        File huge=source(null,new String[]{IMAGES[0]},new byte[][]{png(5000,5000,1)});
        try(ZipFile z=new ZipFile(huge)){ExportReview.inspect(z);fail();}catch(IOException expected){}
        File endless=source(null,new String[]{IMAGES[0]},new byte[][]{png(1200,40000,1)});
        try(ZipFile z=new ZipFile(endless)){ExportReview.inspect(z);fail();}catch(IOException expected){}
    }

    @Test public void unknownOrOldCapturesAreRejected()throws Exception{
        for(String[] kv:new String[][]{{"status","otro"},{"schema","1"}}){
            File f=tmp.newFile();
            JSONObject agent=new JSONObject().put("schema",2).put("package","com.example.app").put("status","finished_partial")
                .put("states",new JSONArray().put(new JSONObject().put("image","screen-0001.png")));
            if(kv[0].equals("schema"))agent.put("schema",1);else agent.put(kv[0],kv[1]);
            try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(f))){put(z,"agent.json",agent.toString().getBytes(StandardCharsets.UTF_8));put(z,"screen-0001.png",png(10,10,1));}
            try(ZipFile z=new ZipFile(f)){ExportReview.inspect(z);fail(Arrays.toString(kv));}catch(IOException expected){}
        }
    }

    @Test public void failedCaptureIsExportedAsPartialEvidenceWithoutRoute()throws Exception{
        File src=source(null,IMAGES,null);
        File failed=tmp.newFile();
        try(ZipFile in=new ZipFile(src);ZipOutputStream z=new ZipOutputStream(new FileOutputStream(failed))){
            Enumeration<? extends ZipEntry> e=in.entries();
            while(e.hasMoreElements()){ZipEntry x=e.nextElement();byte[] b;try(InputStream s=in.getInputStream(x)){b=s.readAllBytes();}
                if(x.getName().equals("agent.json"))b=new JSONObject(new String(b,StandardCharsets.UTF_8)).put("status","error").toString().getBytes(StandardCharsets.UTF_8);
                put(z,x.getName(),b);}
        }
        try(ZipFile z=new ZipFile(failed)){
            ExportReview.ExportPlan plan=ExportReview.inspect(z);
            assertTrue(plan.failed);
            assertNull(plan.route);
        }
        Map<String,byte[]> out=export(failed,new boolean[]{true,true,true},true);
        assertFalse(out.containsKey("route.json"));
        JSONObject agent=new JSONObject(new String(out.get("agent.json"),StandardCharsets.UTF_8));
        assertEquals("error",agent.getString("status"));
        assertFalse(agent.has("error"));
        assertTrue(new String(out.get("REPORT.md"),StandardCharsets.UTF_8).contains("evidencia parcial"));
    }

    @Test public void historicalEngineNamesAreAccepted()throws Exception{
        String slug="a234567890123456789012345678901234567890123456789012345678901234";
        String title=slug+"1234567890123456";
        String[] names={"screens/"+slug+"/12345-"+title+".png","screens/x/001-y.png"};
        Map<String,byte[]> out=export(source(null,names,null),new boolean[]{true,true},false);
        assertTrue(out.containsKey("screen-0002.png"));
        for(String bad:new String[]{"screens/"+slug+"5/001-x.png","screens/x/001-"+title+"7.png","screens/x/1234567-y.png","screens/x/01-y.png"}){
            try(ZipFile z=new ZipFile(source(null,new String[]{bad},null))){ExportReview.inspect(z);fail("accepted "+bad);}catch(IOException expected){}
        }
    }

    @Test public void routeOverSharedLimitIsDropped()throws Exception{
        JSONArray steps=new JSONArray();for(int i=0;i<=ActionPolicy.MAX_ROUTE_STEPS;i++)steps.put(new JSONObject().put("kind","back"));
        JSONObject longRoute=new JSONObject().put("schema",1).put("package","com.example.app").put("steps",steps);
        try(ZipFile z=new ZipFile(source(longRoute,IMAGES,null))){assertNull(ExportReview.inspect(z).route);}
    }

    @Test public void emptySelectionIsRefusedAndLeavesNoAcceptedOutput()throws Exception{
        File src=source(null,IMAGES,null);
        try(ZipFile z=new ZipFile(src)){ExportReview.write(z,ExportReview.inspect(z),new boolean[3],false,tmp.newFile());fail();}catch(IOException expected){}
    }

    @Test public void riskReviewFlagsPersonalDataInTree(){
        assertEquals(Collections.emptyList(),ExportReview.risks(xml("Ajustes de pantalla")));
        assertEquals(Collections.singletonList("correo"),ExportReview.risks(xml("ana.perez@example.com")));
        assertEquals(Collections.singletonList("teléfono"),ExportReview.risks(xml("+34 612 345 678")));
        assertEquals(Collections.singletonList("tarjeta"),ExportReview.risks(xml("4111 1111 1111 1111")));
        assertEquals(Collections.singletonList("documento de identidad"),ExportReview.risks(xml("DNI 12345678Z")));
        assertEquals(Collections.emptyList(),ExportReview.risks(xml("Código 12345678A")));
        assertEquals(Collections.singletonList("cuenta bancaria"),ExportReview.risks(xml("ES91 2100 0418 4502 0005 1332")));
        assertEquals(Collections.singletonList("correo"),ExportReview.risks(xml("ana&#64;example.com")));
        assertEquals(Collections.singletonList("texto escrito"),ExportReview.risks("<node text=\"hola\" content-desc=\"\" class=\"android.widget.EditText\"/>"));
    }

    @Test public void riskReviewIsReportedPerCapture()throws Exception{
        File f=tmp.newFile();
        JSONObject agent=new JSONObject().put("schema",2).put("package","com.example.app").put("status","finished_partial")
            .put("states",new JSONArray().put(new JSONObject().put("image","screen-0001.png").put("xml","screen-0001.xml")).put(new JSONObject().put("image","screen-0002.png")));
        try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(f))){
            put(z,"agent.json",agent.toString().getBytes(StandardCharsets.UTF_8));
            put(z,"screen-0001.png",png(10,10,1));put(z,"screen-0001.xml",xml("yo@example.com").getBytes(StandardCharsets.UTF_8));
            put(z,"screen-0002.png",png(10,10,2));
        }
        try(ZipFile z=new ZipFile(f)){
            ExportReview.ExportPlan plan=ExportReview.inspect(z);
            assertEquals(1,plan.flagged());
            assertEquals(Collections.singletonList("correo"),plan.items.get(0).risks);
            assertNull(plan.route);
        }
    }

    private File longSource(JSONObject agentExtra,JSONObject route,int... routeSteps)throws Exception{
        File f=tmp.newFile();
        JSONArray states=new JSONArray();
        try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(f))){
            for(int i=0;i<routeSteps.length;i++){
                String name=String.format(Locale.ROOT,"screens/inicio/%03d-p.png",i+1);
                states.put(new JSONObject().put("image",name).put("route_step",routeSteps[i]));
                put(z,name,png(720,1600,i+1));
            }
            JSONObject agent=new JSONObject().put("schema",2).put("package","com.example.app").put("status","finished_partial").put("route",route).put("states",states);
            for(Iterator<String> it=agentExtra.keys();it.hasNext();){String k=it.next();agent.put(k,agentExtra.get(k));}
            put(z,"agent.json",agent.toString().getBytes(StandardCharsets.UTF_8));
            put(z,"route.json",route.toString().getBytes(StandardCharsets.UTF_8));
        }
        return f;
    }

    private static JSONObject prefix160(boolean marker)throws JSONException{
        JSONArray steps=new JSONArray();for(int i=0;i<ArchiveValidator.LEGACY_ROUTE_STEPS;i++)steps.put(new JSONObject().put("kind","back"));
        JSONObject r=new JSONObject().put("schema",1).put("package","com.example.app").put("steps",steps);
        if(marker)r.put("truncated",true).put("total_steps",230);
        return r;
    }

    @Test public void truncatedRouteKeepsRealStepsAndMarkerAndIsNotRepeatable()throws Exception{
        File src=longSource(new JSONObject().put("route_truncated",true).put("route_total_steps",230),prefix160(true),0,160,201);
        try(ZipFile z=new ZipFile(src)){
            ExportReview.ExportPlan plan=ExportReview.inspect(z);
            assertNotNull(plan.route);assertTrue(plan.routeTruncated);assertEquals(230,plan.routeTotal);
            assertEquals(201,plan.items.get(2).routeStep);
        }
        File out=tmp.newFile();
        try(ZipFile z=new ZipFile(src)){ExportReview.ExportPlan plan=ExportReview.inspect(z);ExportReview.write(z,plan,new boolean[]{true,true,true},true,out);}
        Map<String,byte[]> m=entries(out);
        JSONObject agent=new JSONObject(new String(m.get("agent.json"),StandardCharsets.UTF_8));
        assertEquals(201,agent.getJSONArray("states").getJSONObject(2).getInt("route_step"));
        assertTrue(agent.getBoolean("route_truncated"));assertEquals(230,agent.getInt("route_total_steps"));
        JSONObject route=new JSONObject(new String(m.get("route.json"),StandardCharsets.UTF_8));
        assertTrue(route.getBoolean("truncated"));assertEquals(230,route.getInt("total_steps"));
        assertTrue(new String(m.get("REPORT.md"),StandardCharsets.UTF_8).contains("truncado"));
        JSONObject check=ArchiveValidator.validate(out);
        assertTrue(check.toString(),check.getBoolean("ok"));
        assertFalse(check.getBoolean("route_ok"));assertTrue(check.getBoolean("route_truncated"));
    }

    @Test public void legacyTruncatedArchiveWithoutMarkerKeepsEvidence()throws Exception{
        File src=longSource(new JSONObject().put("route_truncated",true),prefix160(false),0,170);
        Map<String,byte[]> m=export(src,new boolean[]{true,true},true);
        JSONObject agent=new JSONObject(new String(m.get("agent.json"),StandardCharsets.UTF_8));
        assertEquals(170,agent.getJSONArray("states").getJSONObject(1).getInt("route_step"));
        assertTrue(new JSONObject(new String(m.get("route.json"),StandardCharsets.UTF_8)).getBoolean("truncated"));
    }

    @Test public void stepBeyondUntruncatedRouteStillDropsRoute()throws Exception{
        try(ZipFile z=new ZipFile(longSource(new JSONObject(),prefix160(false),0,161))){assertNull(ExportReview.inspect(z).route);}
    }
}
