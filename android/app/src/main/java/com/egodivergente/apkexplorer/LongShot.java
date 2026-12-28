package com.egodivergente.apkexplorer;

import java.io.IOException;

/**
 * Joins what is seen before and after each scroll into one long image, without anything from Android so it can be tested.
 * Two frames are joined only where they really show the same rows; when that is not certain nothing is added, so the image
 * never has a gap or a repeated piece. Fixed bars appear once: the top ones from the first frame, the bottom ones from the last.
 */
final class LongShot {
    enum Step { ADDED, STILL, UNSURE, FULL }
    interface Rows { void read(int y,int[] argb)throws IOException; }
    interface Sink { void row(int[] argb)throws IOException; }

    private static final int COLS=48, TOLERANCE=5, PLAIN=6, MIN_SHIFT=8, MIN_OVERLAP=48, EVIDENCE=24, SEAM=6;

    /** Brightness of every row in a few columns: enough to recognise a row, small enough to keep two frames of them. */
    static final class Frame {
        final int w, h; final Rows pixels;
        private final byte[] luma; private final boolean[] plain;
        Frame(int w,int h,Rows pixels)throws IOException{
            this.w=w;this.h=h;this.pixels=pixels;luma=new byte[h*COLS];plain=new boolean[h];
            int[] row=new int[w];
            for(int y=0;y<h;y++){
                pixels.read(y,row);
                int low=255,high=0;
                for(int c=0;c<COLS;c++){
                    int from=c*w/COLS,to=Math.max(from+1,(c+1)*w/COLS);long sum=0;
                    for(int x=from;x<to&&x<w;x++){int p=row[x];sum+=(p>>16&255)*3+(p>>8&255)*6+(p&255);}
                    int v=(int)(sum/(10L*(to-from)));luma[y*COLS+c]=(byte)v;low=Math.min(low,v);high=Math.max(high,v);
                }
                plain[y]=high-low<=PLAIN;
            }
        }
        private boolean same(int y,Frame o,int oy){
            // The last column is where the scroll bar fades away.
            for(int i=y*COLS,j=oy*COLS,end=i+COLS-1;i<end;i++,j++)if(Math.abs((luma[i]&255)-(o.luma[j]&255))>TOLERANCE)return false;
            return true;
        }
    }
    /** Row seam of the new frame shows the same as row seam+shift of the previous one. */
    static final class Join { final int shift, seam; Join(int shift,int seam){this.shift=shift;this.seam=seam;} }

    private final Sink sink; private final int maxRows; private final int[] line;
    private Frame last; private int from, written, pieces;

    LongShot(Frame first,Sink sink,int maxRows){last=first;this.sink=sink;this.maxRows=maxRows;line=new int[first.w];pieces=1;}
    int pieces(){return pieces;}
    /** Where row 0 of the last frame would be in the image. */
    int offset(){return written-from;}
    /** Rows of the image if it ended now. */
    int rows(){return written+last.h-from;}

    /**
     * @param top first row of the content that scrolls in the new frame, bottom the row after its last one in the previous
     * @param clear rows of the new frame above this are never used: the stop control is there
     */
    Step add(Frame next,int top,int bottom,int clear)throws IOException{
        if(next.w!=last.w||next.h!=last.h)return Step.UNSURE;
        top=Math.max(0,Math.max(top,clear));bottom=Math.min(bottom,last.h);
        if(still(last,next,top,bottom))return Step.STILL;
        Join j=join(last,next,top,bottom);
        if(j==null||j.seam+j.shift<from)return Step.UNSURE;
        int upTo=j.seam+j.shift;
        if(written+upTo-from+next.h-j.seam>maxRows)return Step.FULL;
        copy(last,from,upTo);
        last=next;from=j.seam;pieces++;
        return Step.ADDED;
    }
    /** Writes what is left of the last frame, fixed bottom bars included. */
    void finish()throws IOException{copy(last,from,last.h);from=last.h;}
    private void copy(Frame f,int a,int b)throws IOException{for(int y=a;y<b;y++){f.pixels.read(y,line);sink.row(line);written++;}}

    /** The scroll moved nothing: at most a detail that changes by itself. */
    static boolean still(Frame a,Frame b,int top,int bottom){
        int seen=0,moved=0;
        for(int y=top;y<bottom;y++){boolean same=b.same(y,a,y);if(!same||!a.plain[y]||!b.plain[y])seen++;if(!same)moved++;}
        return moved*50<=seen;
    }

    /**
     * Null unless there is exactly one shift that explains the overlap. A floating button stays put over the content, so up
     * to two blocks of rows may differ; the seam is as high as possible, before that button, so it is not repeated in every piece.
     */
    static Join join(Frame before,Frame after,int top,int bottom){
        // Bars that did not move with the content, at either end, say nothing about the shift.
        int t=top,b=bottom;
        for(int y=top;y<bottom&&after.same(y,before,y);y++)if(!after.plain[y])t=y+1;
        for(int y=bottom-1;y>=t&&after.same(y,before,y);y--)if(!after.plain[y])b=y;
        int best=0;long bestScore=0;
        long[] scores=new long[Math.max(1,b-t)];
        int[] upTo=new int[Math.max(1,b-t)+1];
        for(int d=MIN_SHIFT;b-t-d>=MIN_OVERLAP;d++){
            int n=b-t-d,block=n/5,allowed=n*8/100+4,hits=0,misses=0;
            for(int i=0;i<n&&misses<=allowed+2*block;i++){
                if(!after.same(t+i,before,t+i+d))misses++;else if(!after.plain[t+i])hits++;
                upTo[i+1]=misses;
            }
            if(misses>allowed+2*block||hits<EVIDENCE)continue;
            // The button hides something in both frames: two blocks, each at another height of the content.
            int one=0,both=0;
            for(int end=block;end<=n;end++){
                if(end>=2*block)one=Math.max(one,upTo[end-block]-upTo[end-2*block]);
                both=Math.max(both,one+upTo[end]-upTo[end-block]);
            }
            int loose=misses-both;
            if(loose>allowed)continue;
            scores[d]=Math.max(1,hits-8L*loose-both/2);
            if(scores[d]>bestScore){bestScore=scores[d];best=d;}
        }
        if(best==0)return null;
        for(int d=0;d<scores.length;d++)if(Math.abs(d-best)>2&&scores[d]*10>=bestScore*8)return null;
        for(int y=t+SEAM;y+SEAM<b-best;y++)if(clean(before,after,y,best,t,b))return new Join(best,y);
        return null;
    }
    private static boolean clean(Frame before,Frame after,int y,int d,int t,int b){
        if(y-SEAM<t||y+SEAM>=b-d)return false;
        for(int i=y-SEAM;i<=y+SEAM;i++)if(!after.same(i,before,i+d))return false;
        return true;
    }
}
