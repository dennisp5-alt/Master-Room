import ai.onnxruntime.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Desktop Java inference smoke for the pinned official model.
 * Synthetic analysis copies only. This is NOT an Android device test. */
public final class OrtJavaSmoke {
    public static void main(String[] args)throws Exception{
        byte[] model=Files.readAllBytes(Path.of(args[0]));
        String digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(model));
        if(!digest.equals("a280825b334797cf677939db8cd5762c0392aedd0ca6415dbc1cd083f045e43c"))throw new AssertionError("Unverified model");
        byte[] pcm=Files.readAllBytes(Path.of(args[1]));
        if(pcm.length%(MelFrontEnd.SAMPLES*4)!=0)throw new AssertionError("Incomplete fixture");
        int n=pcm.length/(MelFrontEnd.SAMPLES*4);
        if(n<1||n>32)throw new AssertionError("Batch outside smoke budget");
        FloatBuffer raw=ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        FloatBuffer feat=ByteBuffer.allocateDirect(n*128*96*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        MelFrontEnd mel=new MelFrontEnd();float[] frame=new float[MelFrontEnd.SAMPLES];
        long start=System.nanoTime();
        while(raw.hasRemaining()){raw.get(frame);int hash=Arrays.hashCode(frame);feat.put(mel.patch(frame));if(hash!=Arrays.hashCode(frame))throw new AssertionError("Mutated frame");}
        feat.flip();
        double featureMs=(System.nanoTime()-start)/1e6;
        OrtEnvironment env=OrtEnvironment.getEnvironment();
        try(OrtSession.SessionOptions options=new OrtSession.SessionOptions()){
            options.setIntraOpNumThreads(2);options.setInterOpNumThreads(1);
            start=System.nanoTime();
            try(OrtSession modelSession=env.createSession(args[0],options);
                OnnxTensor tensor=OnnxTensor.createTensor(env,feat,new long[]{n,128,96})){
                double loadMs=(System.nanoTime()-start)/1e6;
                if(!modelSession.getInputNames().equals(Set.of("melspectrogram"))||!modelSession.getOutputNames().equals(Set.of("activations","embeddings")))throw new AssertionError("Unexpected model schema");
                start=System.nanoTime();
                try(OrtSession.Result out=modelSession.run(Map.of("melspectrogram",tensor),Set.of("activations"))){
                    double inferMs=(System.nanoTime()-start)/1e6;
                    float[][] values=(float[][])out.get("activations").orElseThrow().getValue();
                    if(values.length!=n)throw new AssertionError("Bad batch");
                    ByteBuffer buf=ByteBuffer.allocate(n*400*4).order(ByteOrder.LITTLE_ENDIAN);
                    for(float[] row:values){if(row.length!=400)throw new AssertionError("Bad scores");for(float f:row){if(!Float.isFinite(f)||f<0||f>1)throw new AssertionError("Invalid score");buf.putFloat(f);}}
                    Files.write(Path.of(args[2]),buf.array());
                    System.out.printf(Locale.ROOT,"{\"patches\":%d,\"feature_ms\":%.4f,\"model_load_ms\":%.4f,\"first_inference_ms\":%.4f}%n",n,featureMs,loadMs,inferMs);
                }
            }
        }
    }
}
