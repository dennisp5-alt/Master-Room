package com.dennis.masterroom.genretrial;

import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Seekable PCM WAV input only. Reads bounded windows; never writes to source. */
final class AudioProbe {
    static final int RATE=16000, N=MelFrontEnd.SAMPLES;
    static final int MAX_WINDOWS=9;
    final FileChannel ch;
    final long dataOffset, frames, fileBytes;
    final int rate, channels, bits, block;
    private final int up, down, centre;
    private final double[] kernel;
    static final byte[] PCM_GUID={1,0,0,0,0,0,16,0,(byte)128,0,0,(byte)170,0,56,(byte)155,113};

    AudioProbe(FileChannel channel) throws IOException {
        ch=channel; fileBytes=ch.size();
        if(fileBytes<44)throw new IOException("WAV is too short or not seekable. Select a local PCM WAV file.");
        ByteBuffer h=read(0,12);
        if(!tag(h,0,"RIFF")||!tag(h,8,"WAVE"))throw new IOException("Trial accepts RIFF/WAVE PCM only (not RF64, FLAC, MP3 or float WAV).");
        long end=8+u32(h,4);
        if(end>fileBytes||end<12)throw new IOException("Truncated or invalid RIFF.");
        long pos=12, data=-1, len=0; int sr=0, nc=0, b=0, align=0;boolean fmt=false;
        int chunks=0;
        while(pos+8<=end){
            if(++chunks>10000)throw new IOException("Too many WAV chunks.");
            ByteBuffer c=read(pos,8);long size=u32(c,4), off=pos+8;
            if(size>end-off)throw new IOException("Truncated WAV chunk.");
            if(tag(c,0,"fmt ")){
                if(fmt||size<16||size>65536)throw new IOException("Invalid or duplicate WAV format.");
                ByteBuffer f=read(off,(int)Math.min(size,40));
                int kind=u16(f,0);nc=u16(f,2);long s=u32(f,4);long byteRate=u32(f,8);align=u16(f,12);b=u16(f,14);
                if(kind==65534){
                    if(size<40||u16(f,16)<22||u16(f,18)!=b)throw new IOException("Unsupported extensible PCM layout.");
                    for(int k=0;k<16;k++)if(f.get(24+k)!=PCM_GUID[k])throw new IOException("Only integer PCM is supported.");
                    kind=1;
                }
                if(kind!=1||(nc!=1&&nc!=2)||(b!=16&&b!=24&&b!=32)||s<16000||s>192000||align!=nc*(b/8)||byteRate!=s*align)
                    throw new IOException("Use mono/stereo 16-, 24- or 32-bit integer PCM WAV at a supported rate.");
                sr=(int)s;fmt=true;
            }else if(tag(c,0,"data")){
                if(data!=-1)throw new IOException("Multiple data chunks unsupported.");
                data=off;len=size;
            }
            long next=off+size+(size&1L);
            if(next>end)throw new IOException("Missing RIFF padding.");
            pos=next;
        }
        if(!fmt||data<0||len==0||len%align!=0)throw new IOException("WAV format or complete PCM data missing.");
        int[] allowed={16000,22050,24000,32000,44100,48000,88200,96000,176400,192000};
        boolean known=false;for(int s:allowed)known|=sr==s;
        if(!known)throw new IOException("Unsupported sample rate for research resampler.");
        rate=sr;channels=nc;bits=b;block=align;dataOffset=data;frames=len/align;
        int gcd=gcd(rate,RATE);up=RATE/gcd;down=rate/gcd;
        int m=Math.max(up,down);centre=10*m;
        if(up==1&&down==1){kernel=new double[]{1};}else{
            kernel=new double[2*centre+1];double sum=0, denom=bessel(5);
            for(int i=0;i<kernel.length;i++){
                int k=i-centre;double x=(double)k/m;
                double sinc=k==0?1:Math.sin(Math.PI*x)/(Math.PI*x);
                double t=(double)k/centre;
                double win=bessel(5*Math.sqrt(Math.max(0,1-t*t)))/denom;
                kernel[i]=sinc*win/m;sum+=kernel[i];
            }
            for(int i=0;i<kernel.length;i++)kernel[i]*=up/sum;
        }
    }
    private static int gcd(int a,int b){while(b!=0){int t=a%b;a=b;b=t;}return a;}
    private static double bessel(double x){double s=1,t=1;for(int k=1;k<40;k++){t*=x*x/(4.0*k*k);s+=t;if(t<1e-17*s)break;}return s;}
    private ByteBuffer read(long offset,int size)throws IOException{
        if(offset<0||size<0||offset>fileBytes-size)throw new IOException("WAV read outside file.");
        ByteBuffer b=ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);int stalled=0;
        while(b.hasRemaining()){int n=ch.read(b,offset+b.position());if(n<0||n==0&&++stalled>3)throw new EOFException("Unable to read seekable WAV.");if(n>0)stalled=0;}
        b.flip();return b;
    }
    static boolean tag(ByteBuffer b,int p,String s){for(int i=0;i<s.length();i++)if(b.get(p+i)!=(byte)s.charAt(i))return false;return true;}
    static int u16(ByteBuffer b,int p){return b.getShort(p)&65535;}
    static long u32(ByteBuffer b,int p){return b.getInt(p)&0xffffffffL;}
    double sample(ByteBuffer b,int p){
        if(bits==16)return b.getShort(p)/32768.0;
        if(bits==24){int v=(b.get(p)&255)|((b.get(p+1)&255)<<8)|(b.get(p+2)<<16);return v/8388608.0;}
        return b.getInt(p)/2147483648.0;
    }
    long analysisFrames(){return frames*up/down;}
    static void check(BooleanSupplier stop)throws InterruptedIOException{if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cancelled");}
    static long ceilDiv(long a,long b){return -Math.floorDiv(-a,b);}
    static final class Window {
        final long start;final float[] audio;final double rms, monoLoss;
        Window(long s,float[] a,double r,double l){start=s;audio=a;rms=r;monoLoss=l;}
        double seconds(){return start/16000.0;}
    }
    Window window(long start,BooleanSupplier stop)throws IOException{
        check(stop);
        if(start<0||start>analysisFrames()-N)throw new IOException("Incomplete patch.");
        long begin=start*down, last=(start+N-1)*down;
        long lo=Math.max(0,ceilDiv(begin-centre,up)), hi=Math.min(frames-1,Math.floorDiv(last+centre,up));
        // Include all center samples for the native mono-loss measurement.
        long core0=Math.floorDiv(begin,up),core1=Math.min(frames,ceilDiv((start+N)*down,up));
        lo=Math.min(lo,core0);hi=Math.max(hi,core1-1);
        int count=Math.toIntExact(hi-lo+1);
        if(count>400000)throw new IOException("Analysis window exceeds bounded memory.");
        ByteBuffer b=read(dataOffset+lo*block,count*block);double[] mono=new double[count];
        double stereoEnergy=0,midEnergy=0;
        for(int i=0;i<count;i++){
            if((i&8191)==0)check(stop);
            double l=sample(b,i*block),r=channels==2?sample(b,i*block+bits/8):l;
            double mid=(l+r)*.5;mono[i]=mid;
            if(lo+i>=core0&&lo+i<core1){stereoEnergy+=(l*l+r*r)*.5;midEnergy+=mid*mid;}
        }
        double loss=stereoEnergy==0?0:10*Math.log10(Math.max(midEnergy,1e-300)/Math.max(stereoEnergy,1e-300));
        float[] out=new float[N];double energy=0;
        for(int j=0;j<N;j++){
            if((j&1023)==0)check(stop);
            double y=0;
            if(up==1&&down==1)y=mono[Math.toIntExact(start+j-lo)];
            else{
                long t=(start+j)*down;
                long first=Math.max(lo,ceilDiv(t-centre,up)),end=Math.min(hi,Math.floorDiv(t+centre,up));
                for(long i=first;i<=end;i++)y+=mono[(int)(i-lo)]*kernel[(int)(t-i*up+centre)];
            }
            out[j]=(float)y;energy+=(double)out[j]*out[j];
        }
        return new Window(start,out,Math.sqrt(energy/N),loss);
    }
    static final class Selection {
        final List<Window> active;final int tested,quiet,phase;
        Selection(List<Window> a,int t,int q,int p){active=a;tested=t;quiet=q;phase=p;}
    }
    Selection select(BooleanSupplier stop,java.util.function.IntConsumer progress)throws IOException{
        long total=analysisFrames();
        int n=(int)Math.min(MAX_WINDOWS,total/N);
        if(n<3)return new Selection(Collections.emptyList(),0,0,0);
        List<Window> all=new ArrayList<>();double peak=0;
        for(int i=0;i<n;i++){
            long s=(total-N)*i/(n-1);
            Window w=window(s,stop);all.add(w);if(w.monoLoss>=-10)peak=Math.max(peak,w.rms);progress.accept(i+1);
        }
        double threshold=Math.max(1e-5,peak*Math.pow(10,-30.0/20));
        List<Window> active=new ArrayList<>();int quiet=0,phase=0;
        for(Window w:all){if(w.monoLoss<-10)phase++;else if(w.rms<threshold)quiet++;else active.add(w);}
        return new Selection(active,n,quiet,phase);
    }
    String sha(BooleanSupplier stop)throws IOException{
        try{
            MessageDigest md=MessageDigest.getInstance("SHA-256");ByteBuffer b=ByteBuffer.allocate(128*1024);
            long pos=0;int stalled=0;
            while(pos<fileBytes){check(stop);b.clear();b.limit((int)Math.min(b.capacity(),fileBytes-pos));int n=ch.read(b,pos);
                if(n<0||n==0&&++stalled>3)throw new EOFException("Source changed or unreadable.");
                if(n>0){stalled=0;md.update(b.array(),0,n);pos+=n;}
            }
            if(ch.size()!=fileBytes)throw new IOException("Source size changed during analysis.");
            return hex(md.digest());
        }catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    static String hex(byte[] b){StringBuilder s=new StringBuilder(b.length*2);for(byte v:b)s.append(String.format(Locale.ROOT,"%02x",v&255));return s.toString();}
}
