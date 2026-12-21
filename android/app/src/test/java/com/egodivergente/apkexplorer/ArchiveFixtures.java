package com.egodivergente.apkexplorer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Synthetic archives shaped like Engine.zip(); no real captures are used. */
final class ArchiveFixtures {
    static final byte[] PNG={(byte)0x89,'P','N','G',13,10,26,10,0,0,0,0};

    static JSONObject click(String label)throws JSONException{return new JSONObject().put("kind","click").put("label",label).put("resource_id","id/"+label).put("class","android.widget.Button");}

    static JSONObject route(String pkg,JSONArray steps)throws JSONException{return new JSONObject().put("schema",1).put("package",pkg).put("steps",steps);}

    static JSONObject agent(String pkg,String status,JSONArray steps,int... routeSteps)throws JSONException{
        JSONArray states=new JSONArray();
        for(int i=0;i<routeSteps.length;i++){
            String stem=String.format(Locale.ROOT,"screens/inicio/%03d-pantalla-%d",i+1,i+1);
            states.put(new JSONObject().put("image",stem+".png").put("xml",stem+".xml").put("route_step",routeSteps[i]).put("title","Pantalla "+(i+1)).put("section","inicio"));
        }
        return new JSONObject().put("schema",2).put("package",pkg).put("status",status).put("app_version","1.0").put("app_version_code",1).put("started_at",1000L)
            .put("environment",new JSONObject().put("width",720).put("height",1600).put("density_dpi",320).put("font_scale","1.0").put("night_mode",32).put("locale","es-ES").put("sdk",35).put("model","SIM"))
            .put("mode","native_virtual_display").put("replay",false).put("route",route(pkg,steps)).put("states",states);
    }

    static Map<String,byte[]> entries(JSONObject agent)throws JSONException{
        Map<String,byte[]> out=new LinkedHashMap<>();
        out.put("agent.json",agent.toString(2).getBytes(StandardCharsets.UTF_8));
        out.put("route.json",agent.getJSONObject("route").toString(2).getBytes(StandardCharsets.UTF_8));
        JSONArray states=agent.getJSONArray("states");
        for(int i=0;i<states.length();i++){out.put(states.getJSONObject(i).getString("image"),PNG);out.put(states.getJSONObject(i).getString("xml"),"<hierarchy/>".getBytes(StandardCharsets.UTF_8));}
        return out;
    }

    static File write(File file,Map<String,byte[]> entries)throws IOException{
        try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(file))){
            for(Map.Entry<String,byte[]> e:entries.entrySet()){z.putNextEntry(new ZipEntry(e.getKey()));z.write(e.getValue());z.closeEntry();}
        }
        return file;
    }

    static File writeStored(File file,Map<String,byte[]> entries)throws IOException{
        try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(file))){
            for(Map.Entry<String,byte[]> e:entries.entrySet()){
                ZipEntry entry=new ZipEntry(e.getKey());CRC32 crc=new CRC32();crc.update(e.getValue());
                entry.setMethod(ZipEntry.STORED);entry.setSize(e.getValue().length);entry.setCompressedSize(e.getValue().length);entry.setCrc(crc.getValue());
                z.putNextEntry(entry);z.write(e.getValue());z.closeEntry();
            }
        }
        return file;
    }

    static File valid(File file,String pkg)throws Exception{
        return write(file,entries(agent(pkg,"finished_partial",new JSONArray().put(click("Ajustes")),0,1)));
    }

    private ArchiveFixtures(){}
}
