package com.egodivergente.apkexplorer;

import java.io.*;
import java.util.zip.*;

/**
 * Writes a PNG row by row without knowing its height beforehand, so a long capture is never whole in memory. With halve,
 * every 2 × 2 pixels become one: a very dense screen stays readable and the file reasonable.
 */
final class PngStream implements Closeable {
    private static final byte[] SIGNATURE={(byte)0x89,'P','N','G',0x0d,0x0a,0x1a,0x0a};
    private static final int CHUNK=64*1024;

    private final RandomAccessFile file;
    private final Deflater deflater=new Deflater(6);
    private final byte[] out=new byte[CHUNK];
    private final boolean halve;
    private final int width, line;
    private final int[] sums;
    private byte[] raw, above;
    private final byte[] filtered;
    private int height;
    private boolean odd, done;

    /** @param pixels width of the rows that will be given */
    PngStream(File target,int pixels,boolean halve)throws IOException{
        this.halve=halve;width=halve?pixels/2:pixels;line=width*3;
        if(width<1)throw new IOException("width");
        sums=new int[halve?line:0];raw=new byte[line];above=new byte[line];filtered=new byte[line+1];
        file=new RandomAccessFile(target,"rw");
        try{file.setLength(0);file.write(SIGNATURE);header(0);}catch(IOException e){close();throw e;}
    }
    int width(){return width;}
    int height(){return height;}
    long bytes()throws IOException{return file.getFilePointer();}

    void row(int[] argb)throws IOException{
        if(!halve){
            for(int x=0,i=0;x<width;x++){int p=argb[x];raw[i++]=(byte)(p>>16);raw[i++]=(byte)(p>>8);raw[i++]=(byte)p;}
            store();return;
        }
        for(int x=0,i=0;x<width;x++,i+=3)for(int k=0;k<2;k++){int p=argb[2*x+k];sums[i]+=p>>16&255;sums[i+1]+=p>>8&255;sums[i+2]+=p&255;}
        odd=!odd;
        if(odd)return;
        for(int i=0;i<line;i++){raw[i]=(byte)(sums[i]+2>>2);sums[i]=0;}
        store();
    }
    /** The row as its difference with the one above or with the pixel on the left, whichever is smaller. */
    private void store()throws IOException{
        long up=0,left=0;
        for(int i=0;i<line;i++){up+=Math.abs((byte)(raw[i]-above[i]));left+=Math.abs((byte)(raw[i]-(i<3?0:raw[i-3])));}
        boolean useUp=up<=left;filtered[0]=(byte)(useUp?2:1);
        for(int i=0;i<line;i++)filtered[i+1]=(byte)(raw[i]-(useUp?above[i]:i<3?0:raw[i-3]));
        byte[] t=above;above=raw;raw=t;
        height++;
        deflater.setInput(filtered);
        while(!deflater.needsInput())flush();
    }
    private void flush()throws IOException{int n=deflater.deflate(out);if(n>0)chunk("IDAT",out,n);}
    /** Nothing is valid until this: the height is written now. */
    void finish()throws IOException{
        if(done)return;
        if(height==0)throw new IOException("empty");
        done=true;deflater.finish();
        while(!deflater.finished())flush();
        chunk("IEND",out,0);
        file.seek(SIGNATURE.length);header(height);
    }
    private void header(int h)throws IOException{
        chunk("IHDR",new byte[]{(byte)(width>>24),(byte)(width>>16),(byte)(width>>8),(byte)width,(byte)(h>>24),(byte)(h>>16),(byte)(h>>8),(byte)h,8,2,0,0,0},13);
    }
    private void chunk(String type,byte[] data,int n)throws IOException{
        byte[] name=type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        CRC32 crc=new CRC32();crc.update(name);crc.update(data,0,n);
        file.writeInt(n);file.write(name);file.write(data,0,n);file.writeInt((int)crc.getValue());
    }
    @Override public void close()throws IOException{deflater.end();file.close();}
}
