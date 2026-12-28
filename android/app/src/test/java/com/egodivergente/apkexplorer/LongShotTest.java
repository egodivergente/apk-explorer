package com.egodivergente.apkexplorer;

import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class LongShotTest {
    @Rule public TemporaryFolder tmp=new TemporaryFolder();
    private static final int W=240,H=800,TOP=80,BOTTOM=60,VIEW=H-TOP-BOTTOM,BUTTON=0xffd02030;

    /** Lines of text on white: 14 rows that are like no other and 8 blank ones. */
    private static int text(int y,int x,int seed){if(y%22>=14)return 0xffffffff;int h=seed*7919+y*48271+x/5*31;h^=h>>>15;h*=0x2c1b3c6d;h^=h>>>12;h*=0x297a2d39;h^=h>>>15;return gray(h&255);}
    private static int gray(int v){return 0xff000000|v<<16|v<<8|v;}
    private static int page(int y,int x){return text(y,x,1);}
    private static int bar(int y,int x){return text(y,x,99);}
    private interface Page { int at(int y,int x); }

    private static LongShot.Frame screen(Page page,int scroll,boolean button)throws IOException{
        return new LongShot.Frame(W,H,(y,row)->{
            for(int x=0;x<W;x++)row[x]=y<TOP?bar(y,x):y>=H-BOTTOM?bar(y+500,x):button&&y>=600&&y<660&&x>=170&&x<230?BUTTON:page.at(y-TOP+scroll,x);
        });
    }
    private static final class Out implements LongShot.Sink { final List<int[]> rows=new ArrayList<>(); public void row(int[] r){rows.add(r.clone());} }
    private static LongShot.Step add(LongShot l,LongShot.Frame f)throws IOException{return l.add(f,TOP,H-BOTTOM,0);}

    @Test public void joinsOnRealOverlapWithoutGapsRepeatsOrFixedBars()throws Exception{
        int end=2000-VIEW;Out out=new Out();
        LongShot l=new LongShot(screen(LongShotTest::page,0,false),out,20000);
        int at=0;
        while(at<end){at=Math.min(end,at+331);assertEquals(LongShot.Step.ADDED,add(l,screen(LongShotTest::page,at,false)));}
        assertEquals("the bottom of the page moves nothing",LongShot.Step.STILL,add(l,screen(LongShotTest::page,at,false)));
        assertEquals(TOP+2000+BOTTOM,l.rows());
        l.finish();
        assertEquals(TOP+2000+BOTTOM,out.rows.size());
        for(int y=0;y<out.rows.size();y++)for(int x=0;x<W;x+=7)
            assertEquals("row "+y,y<TOP?bar(y,x):y<TOP+2000?page(y-TOP,x):bar(y-TOP-2000+H-BOTTOM+500,x),out.rows.get(y)[x]);
    }

    @Test public void aFloatingButtonOfTheAppIsNotRepeatedInEveryPiece()throws Exception{
        Out out=new Out();
        LongShot l=new LongShot(screen(LongShotTest::page,0,true),out,20000);
        for(int at=330;at<=990;at+=330)assertEquals(LongShot.Step.ADDED,add(l,screen(LongShotTest::page,at,true)));
        l.finish();
        int seen=0;for(int[] r:out.rows)if(r[200]==BUTTON)seen++;
        assertEquals(H+990,out.rows.size());assertEquals(60,seen);
    }

    @Test public void nothingIsJoinedWithoutCertainty()throws Exception{
        Out out=new Out();
        LongShot l=new LongShot(screen(LongShotTest::page,0,false),out,20000);
        assertEquals("another screen",LongShot.Step.UNSURE,add(l,screen((y,x)->text(y,x,5),0,false)));
        assertEquals(1,l.pieces());l.finish();assertEquals("what there was is kept whole",H,out.rows.size());
        Page rows=(y,x)->page(y%44,x);
        assertEquals("rows that are all alike fit in several places",LongShot.Step.UNSURE,add(new LongShot(screen(rows,0,false),out,20000),screen(rows,10,false)));
        assertEquals("nothing in common",LongShot.Step.UNSURE,add(new LongShot(screen(LongShotTest::page,0,false),out,20000),screen(LongShotTest::page,VIEW+50,false)));
    }

    @Test public void stopsAtTheSizeLimit()throws Exception{
        Out out=new Out();
        LongShot l=new LongShot(screen(LongShotTest::page,0,false),out,H+400);
        assertEquals(LongShot.Step.ADDED,add(l,screen(LongShotTest::page,330,false)));
        assertEquals(LongShot.Step.FULL,add(l,screen(LongShotTest::page,660,false)));
        l.finish();assertEquals(H+330,out.rows.size());
    }

    @Test public void thePngWrittenByRowsReadsBackTheSame()throws Exception{
        File f=tmp.newFile();
        try(PngStream png=new PngStream(f,W,false)){int[] row=new int[W];for(int y=0;y<300;y++){for(int x=0;x<W;x++)row[x]=y%3==0?page(y,x):0xff000000|x<<16|y%256<<8|7;png.row(row);}png.finish();assertEquals(300,png.height());}
        int[][] back=read(f);
        assertEquals(300,back.length);assertEquals(W,back[0].length);
        for(int y=0;y<300;y++)for(int x=0;x<W;x++)assertEquals(y%3==0?page(y,x):0xff000000|x<<16|y%256<<8|7,back[y][x]);
    }

    @Test public void aVeryDenseScreenIsWrittenAtHalfItsSize()throws Exception{
        File f=tmp.newFile();
        try(PngStream png=new PngStream(f,8,true)){for(int y=0;y<6;y++){int[] row=new int[8];Arrays.fill(row,y%2==0?0xff102030:0xff304050);png.row(row);}png.finish();}
        int[][] back=read(f);
        assertEquals(3,back.length);assertEquals(4,back[0].length);
        for(int[] row:back)for(int p:row)assertEquals(0xff203040,p);
    }

    /** Just enough PNG: 8-bit RGB, checking every CRC. The Android classes used elsewhere do not exist here. */
    static int[][] read(File f)throws Exception{
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(f)))){
            assertEquals(0x89504e470d0a1a0aL,in.readLong());
            ByteArrayOutputStream packed=new ByteArrayOutputStream();int w=0,h=0;
            while(true){
                byte[] data=new byte[in.readInt()],name=new byte[4];in.readFully(name);in.readFully(data);
                java.util.zip.CRC32 crc=new java.util.zip.CRC32();crc.update(name);crc.update(data);assertEquals((int)crc.getValue(),in.readInt());
                String type=new String(name,"US-ASCII");
                if(type.equals("IHDR")){java.nio.ByteBuffer b=java.nio.ByteBuffer.wrap(data);w=b.getInt();h=b.getInt();assertEquals(8,data[8]);assertEquals(2,data[9]);}
                if(type.equals("IDAT"))packed.write(data);
                if(type.equals("IEND"))break;
            }
            assertEquals("nothing after the end",-1,in.read());
            int[][] out=new int[h][w];byte[] line=new byte[w*3],above=new byte[w*3];
            try(DataInputStream raw=new DataInputStream(new java.util.zip.InflaterInputStream(new ByteArrayInputStream(packed.toByteArray())))){
                for(int y=0;y<h;y++){
                    int filter=raw.read();raw.readFully(line);
                    assertTrue(filter==1||filter==2);
                    for(int i=0;i<line.length;i++)line[i]+=filter==2?above[i]:i<3?0:line[i-3];
                    for(int x=0;x<w;x++)out[y][x]=0xff000000|(line[x*3]&255)<<16|(line[x*3+1]&255)<<8|line[x*3+2]&255;
                    byte[] t=above;above=line;line=t;
                }
                assertEquals(-1,raw.read());
            }
            return out;
        }
    }
}
