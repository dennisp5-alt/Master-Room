package com.dennis.masterroom.genretrial;
import ai.onnxruntime.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.function.*;
import android.os.Debug;
import android.os.Build;

final class GenreEngine {
    static final class Inference implements AutoCloseable {
        final OrtEnvironment env;final OrtSession.SessionOptions opt;final OrtSession sess;
        final ScoreBounds.Audit bounds=new ScoreBounds.Audit();
        Inference(File f)throws Exception{
            VerifiedFiles.verify(f,true);
            env=OrtEnvironment.getEnvironment();opt=new OrtSession.SessionOptions();
            OrtSession opened=null;
            try{
                opt.setIntraOpNumThreads(2);opt.setInterOpNumThreads(1);
                opened=env.createSession(f.getAbsolutePath(),opt);
                if(!opened.getInputNames().equals(Collections.singleton("melspectrogram"))||!opened.getOutputNames().equals(new HashSet<>(Arrays.asList("activations","embeddings"))))throw new IOException("Pinned model tensor names mismatch.");
                sess=opened;
            }catch(Exception e){if(opened!=null)opened.close();opt.close();throw e;}
        }
        float[] infer(float[] f)throws Exception{
            if(f.length!=128*96)throw new IOException("Bad feature shape.");
            FloatBuffer buf=ByteBuffer.allocateDirect(f.length*4).order(ByteOrder.nativeOrder()).asFloatBuffer();buf.put(f).flip();
            try(OnnxTensor t=OnnxTensor.createTensor(env,buf,new long[]{1,128,96});OrtSession.Result result=sess.run(Collections.singletonMap("melspectrogram",t),Collections.singleton("activations"))){
                float[][] a=(float[][])result.get("activations").orElseThrow(()->new IllegalStateException("Missing output")).getValue();
                if(a.length!=1)throw new IOException("Wrong model output batch size: "+a.length);
                return bounds.accept(a[0]);
            }
        }
        public void close()throws OrtException{try{sess.close();}finally{opt.close();}}
    }
    static int[] ranks(double[] a){
        Integer[] i=new Integer[a.length];for(int j=0;j<a.length;j++)i[j]=j;
        Arrays.sort(i,(l,r)->{int c=Double.compare(a[r],a[l]);return c==0?Integer.compare(l,r):c;});
        return Arrays.stream(i).mapToInt(Integer::intValue).toArray();
    }
    static int[] ranks(float[] a){double[] d=new double[a.length];for(int i=0;i<a.length;i++)d[i]=a[i];return ranks(d);}
    /** Conservative exact Discogs style aliases. No era inference or curve generation. */
    static String profile(String label){
        String[] parts=label.split("---",2);if(parts.length!=2)return null;
        String s=parts[1].toLowerCase(Locale.ROOT);
        switch(s){
            case "country": return "Country";
            case "honky tonk": case "honky-tonk": return "Honky Tonk";
            case "bluegrass": return "Bluegrass";
            case "country rock": return "Country Rock";
            case "folk": case "americana": return "Folk / Americana";
            case "acoustic": return "Acoustic";
            case "classic rock": return "Classic Rock";
            case "southern rock": return "Southern Rock";
            case "hard rock": return "Hard Rock";
            case "arena rock": return "Rock";
            case "heavy metal": case "thrash": case "death metal": return "Metal";
            case "grunge": return "Grunge";
            case "punk": case "punk rock": return "Punk";
            case "indie rock": return "Indie";
            case "alternative rock": return "Alt Rock";
            case "pop rock": return "Pop Rock";
            case "soft rock": return "Soft Rock";
            case "prog rock": return "Prog Rock";
            case "new wave": case "synth-pop": case "synthpop": case "synthwave": return "Synth Pop";
            case "dance-pop": return "Dance Pop";
            case "eurodance": return "Eurodance";
            case "disco": case "funk": return "Funk / Disco";
            case "house": case "deep house": case "progressive house": return "House";
            case "trance": return "Trance";
            case "drum n bass": case "drum and bass": return "Drum & Bass";
            case "soul": case "rhythm & blues": case "contemporary r&b": return "R&B / Soul";
            case "hip hop": case "boom bap": case "gangsta": return "Hip-Hop";
            case "trap": return "Trap";
            case "reggae": return "Reggae";
            case "swing": return "Swing";
            case "lo-fi": return "Lo-Fi";
            case "ambient": return "Ambient";
            default: return null;
        }
    }
    static final class Summary {
        final double[] mean=new double[400], min=new double[400],max=new double[400];
        final int[] top3=new int[400];final int[] order;final List<String> suggestions=new ArrayList<>();
        final String reason;
        Summary(List<float[]> scores,List<String> classes){
            Arrays.fill(min,Double.POSITIVE_INFINITY);
            int nonmusic=0;
            if(scores.size()<3||classes.size()!=400)throw new IllegalArgumentException("Insufficient model results.");
            for(float[] row:scores){
                if(row.length!=400)throw new IllegalArgumentException("Bad activation length");
                for(int i=0;i<400;i++){float v=row[i];if(!Float.isFinite(v)||v<0||v>1)throw new IllegalArgumentException("Bad activation");mean[i]+=v/scores.size();min[i]=Math.min(min[i],v);max[i]=Math.max(max[i],v);}
                int[] ranks=ranks(row);if(classes.get(ranks[0]).startsWith("Non-Music---"))nonmusic++;
                for(int i=0;i<3;i++)top3[ranks[i]]++;
            }
            order=ranks(mean);
            if(classes.get(order[0]).startsWith("Non-Music---")||nonmusic*2>=scores.size())reason="No profile suggestion: non-music leads the aggregate or at least half the sampled patches.";
            else{
                // Show mapped tags only if repeated in the top three of >= half the patches.
                // This editorial consistency gate is uncalibrated; no automatic selection.
                for(int k=0;k<10&&suggestions.size()<3;k++){int idx=order[k];String p=profile(classes.get(idx));
                    if(top3[idx]*2>=scores.size()&&p!=null&&!suggestions.contains(p))suggestions.add(p);
                }
                reason=suggestions.isEmpty()?"No mapped style repeated in enough patches; manual review.":"Exploratory existing profile candidates only; approve by listening. No era inferred.";
            }
        }
    }
    static String run(AudioProbe source,File dir,String name,String intent,BooleanSupplier stop,Consumer<String> progress)throws Exception{
        long t0=System.nanoTime();long nativeBefore=Debug.getNativeHeapAllocatedSize();long pssBefore=Debug.getPss();
        progress.accept("Verifying original WAV…");String before=source.sha(stop);
        List<String> classes=VerifiedFiles.classes(VerifiedFiles.labels(dir));
        // Require both pinned files even when the signal is unsuitable.
        VerifiedFiles.verify(VerifiedFiles.model(dir),true);
        long t1=System.nanoTime();AudioProbe.Selection sel=source.select(stop,n->progress.accept("Reading analysis window "+n+"…"));
        long t2=System.nanoTime();
        StringBuilder r=new StringBuilder("MASTER ROOM GENRE RESEARCH 0.8.1\nADVISORY ONLY — NOT A MASTERING ENGINE\n\n");
        r.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" | Android ").append(Build.VERSION.RELEASE).append(" | SDK ").append(Build.VERSION.SDK_INT).append(" | ").append(Arrays.toString(Build.SUPPORTED_ABIS)).append('\n');
        r.append("Recording: ").append(name).append('\n');
        r.append(String.format(Locale.ROOT,"WAV: %.2f s | %d Hz | %d ch | %d-bit PCM\n",source.frames/(double)source.rate,source.rate,source.channels,source.bits));
        r.append("Source file SHA-256 before: ").append(before).append('\n');
        r.append("Reference model: Discogs-EffNet 400-style | pinned SHA-256 ").append(VerifiedFiles.MODEL_SHA).append('\n');
        r.append("Metadata: pinned SHA-256 ").append(VerifiedFiles.LABEL_SHA).append("\n");
        r.append("Runtime: ONNX Runtime Android 1.22.0 CPU, 2 threads\nOptional intended style (not used by model): ").append(intent.trim().isEmpty()?"not supplied":intent).append("\n\n");
        r.append(String.format(Locale.ROOT,"Sampling: %d tested / %d active / %d quiet / %d excessive mono loss\n",sel.tested,sel.active.size(),sel.quiet,sel.phase));
        r.append("Each patch: 2.064 s; separate mono/16 kHz analysis; original untouched. Minimum three non-overlapping active patches.\n");
        long loadNs=0,featureNs=0,inferNs=0;
        if(sel.active.size()<3){r.append("\nABSTAIN — insufficient active non-overlapping audio for this trial. No inference run.\n");}
        else{
            List<float[]> scores=new ArrayList<>();MelFrontEnd mel=new MelFrontEnd();
            progress.accept("Opening verified local model…");long start=System.nanoTime();
            try(Inference model=new Inference(VerifiedFiles.model(dir))){
                loadNs=System.nanoTime()-start;
                for(AudioProbe.Window w:sel.active){
                    AudioProbe.check(stop);progress.accept("Analysing section "+(scores.size()+1)+" of "+sel.active.size()+"…");
                    start=System.nanoTime();float[] feat=mel.patch(w.audio);featureNs+=System.nanoTime()-start;
                    start=System.nanoTime();float[] score;
                    try{score=model.infer(feat);}
                    catch(IOException ex){throw new IOException(String.format(Locale.ROOT,"Section %d at %.2f s: %s",scores.size()+1,w.seconds(),ex.getMessage()),ex);}
                    inferNs+=System.nanoTime()-start;AudioProbe.check(stop);scores.add(score);
                }
                r.append("\nScore validation: ").append(model.bounds.report()).append('\n');
            }
            Summary s=new Summary(scores,classes);
            r.append("\nProfile candidates (unvalidated)\n");
            r.append(s.suggestions.isEmpty()?"None":String.join(" / ",s.suggestions)).append('\n').append(s.reason).append('\n');
            r.append("Rule: mapped style must appear in top three of at least half the active windows, within the ten highest mean labels. No automatic profile application or confidence percentage.\n");
            r.append("\nAudio labels — mean | range | top-three count\n");
            for(int k=0;k<10;k++){int i=s.order[k];r.append(String.format(Locale.ROOT,"%s | %.4f | %.4f–%.4f | %d/%d\n",classes.get(i),s.mean[i],s.min[i],s.max[i],s.top3[i],scores.size()));}
            r.append("\nSection evidence (top three model activations)\n");
            for(int k=0;k<scores.size();k++){
                AudioProbe.Window w=sel.active.get(k);float[] a=scores.get(k);int[] order=ranks(a);
                r.append(String.format(Locale.ROOT,"%.2fs | mono change %.2f dB | RMS %.1f dBFS\n",w.seconds(),w.monoLoss,20*Math.log10(w.rms)));
                for(int j=0;j<3;j++)r.append(String.format(Locale.ROOT,"  %s %.4f\n",classes.get(order[j]),a[order[j]]));
            }
        }
        AudioProbe.check(stop);progress.accept("Rechecking original WAV…");long t3=System.nanoTime();String after=source.sha(stop);long t4=System.nanoTime();
        if(!before.equals(after))throw new IOException("Source changed during analysis: results discarded.");
        r.append("\nSource file SHA-256 after: ").append(after).append("\nSource unchanged: PASS\n");
        r.append(String.format(Locale.ROOT,"Elapsed %.2f s | initial hash/validation %.2f s | window read/resample %.2f s | model load %.2f s | mel %.2f s | inference %.2f s | final hash %.2f s\n",(t4-t0)/1e9,(t1-t0)/1e9,(t2-t1)/1e9,loadNs/1e9,featureNs/1e9,inferNs/1e9,(t4-t3)/1e9));
        r.append(String.format(Locale.ROOT,"Process PSS snapshots: %d → %d KiB; native allocated heap snapshots: %.1f → %.1f MiB. Not peak values.\n",pssBefore,Debug.getPss(),nativeBefore/1048576.0,Debug.getNativeHeapAllocatedSize()/1048576.0));
        r.append("Scores are multi-label model activations, not calibrated confidence. Genre, era and mastering suitability are not proven. No processing, upload or saved master.\n");
        return r.toString();
    }
}
