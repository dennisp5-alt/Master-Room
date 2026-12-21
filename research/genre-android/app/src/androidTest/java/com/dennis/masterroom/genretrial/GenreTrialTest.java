package com.dennis.masterroom.genretrial;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.app.Activity;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

public class GenreTrialTest {
    Context ctx(){return InstrumentationRegistry.getInstrumentation().getTargetContext();}
    Context assets(){return InstrumentationRegistry.getInstrumentation().getContext();}
    File staged()throws Exception{
        File dir=Files.createTempDirectory(ctx().getCacheDir().toPath(),"genre-test").toFile();
        VerifiedFiles.install(assets().getAssets().open("model.onnx"),dir,true);
        VerifiedFiles.install(assets().getAssets().open("model.json"),dir,false);
        return dir;
    }
    void clean(File dir){File[] files=dir.listFiles();if(files!=null)for(File f:files)f.delete();dir.delete();}
    float[] floats(String name,int n)throws Exception{
        byte[] b=new byte[n*4];
        try(DataInputStream in=new DataInputStream(assets().getAssets().open(name))){in.readFully(b);assertEquals(-1,in.read());}
        float[] f=new float[n];ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(f);return f;
    }
    @Test public void exactImportAndRejectCorruption()throws Exception{
        File d=staged();try{
            assertEquals(400,VerifiedFiles.classes(VerifiedFiles.labels(d)).size());
            byte[] b=Files.readAllBytes(VerifiedFiles.model(d).toPath());b[245]^=1;
            try{VerifiedFiles.install(new ByteArrayInputStream(b),d,true);fail("Corrupt import accepted");}catch(IOException expected){}
            VerifiedFiles.verify(VerifiedFiles.model(d),true);
        }finally{clean(d);}
    }
    @Test public void pinnedSyntheticAndroidInference()throws Exception{
        File d=staged();try{
            float[] raw=floats("synthetic.f32",9*MelFrontEnd.SAMPLES),ref=floats("reference_activations.f32",9*400);
            MelFrontEnd m=new MelFrontEnd();double max=0;
            try(GenreEngine.Inference engine=new GenreEngine.Inference(VerifiedFiles.model(d))){
                for(int i=0;i<9;i++){
                    float[] a=engine.infer(m.patch(Arrays.copyOfRange(raw,i*MelFrontEnd.SAMPLES,(i+1)*MelFrontEnd.SAMPLES)));
                    assertEquals(400,a.length);
                    for(int j=0;j<400;j++)max=Math.max(max,Math.abs(a[j]-ref[i*400+j]));
                }
            }
            android.util.Log.i("GenreTrialTest","Android synthetic max absolute activation error: "+max);
            assertTrue("Activation error "+max,max<=1e-4);
        }finally{clean(d);}
    }
    File wav(File dir,String name,int rate,int bits,int seconds,int mode)throws Exception{
        File f=new File(dir,name);int frames=rate*seconds,bytes=bits/8*2;
        ByteBuffer b=ByteBuffer.allocate(44+frames*bytes).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'R','I','F','F'}).putInt(36+frames*bytes).put(new byte[]{'W','A','V','E','f','m','t',' '}).putInt(16).putShort((short)1).putShort((short)2).putInt(rate).putInt(rate*bytes).putShort((short)bytes).putShort((short)bits).put(new byte[]{'d','a','t','a'}).putInt(frames*bytes);
        for(int i=0;i<frames;i++){
            int x=mode==2?0:(int)(Math.sin(2*Math.PI*440*i/rate)*(bits==16?8000:2000000));
            for(int k=0;k<2;k++){int v=k==1&&mode==1?-x:x;for(int j=0;j<bits/8;j++)b.put((byte)(v>>(8*j)));}
        }
        Files.write(f.toPath(),b.array());return f;
    }
    @Test public void selectionAndSourceIntegrity()throws Exception{
        File d=staged();try{
            for(int mode=0;mode<4;mode++){
                File f=wav(d,"case"+mode+".wav",mode==0?44100:48000,mode==0?24:16,mode==3?3:7,mode==3?0:mode);
                try(RandomAccessFile in=new RandomAccessFile(f,"r")){
                    AudioProbe p=new AudioProbe(in.getChannel());String hash=p.sha(()->false);
                    AudioProbe.Selection s=p.select(()->false,x->{});
                    assertEquals(mode==0?3:0,s.active.size());
                    if(mode==1)assertEquals(3,s.phase);
                    if(mode==2)assertEquals(3,s.quiet);
                    if(mode==0){
                        for(int i=1;i<s.active.size();i++)assertTrue(s.active.get(i).start-s.active.get(i-1).start>=MelFrontEnd.SAMPLES);
                        String report=GenreEngine.run(p,d,"synthetic.wav","country",()->false,x->{});
                        assertTrue(report.contains("Source unchanged: PASS"));
                        assertTrue(report.contains("not used by model"));
                    }else{
                        String report=GenreEngine.run(p,d,"synthetic.wav","",()->false,x->{});
                        assertTrue(report.contains("ABSTAIN"));assertTrue(report.contains("Source unchanged: PASS"));
                    }
                    assertEquals(hash,p.sha(()->false));
                }
            }
        }finally{clean(d);}
    }
    @Test public void appLaunchAndNoNetworkPermission()throws Exception{
        Context c=ctx();assertEquals("com.dennis.masterroom.genretrial",c.getPackageName());
        assertEquals(PackageManager.PERMISSION_DENIED,c.checkSelfPermission(android.Manifest.permission.INTERNET));
        Intent i=new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity a=InstrumentationRegistry.getInstrumentation().startActivitySync(i);
        assertNotNull(a);InstrumentationRegistry.getInstrumentation().runOnMainSync(a::finish);
    }
}
