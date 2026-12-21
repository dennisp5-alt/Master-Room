package com.dennis.masterroom.genretrial;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

final class VerifiedFiles {
    static final String MODEL_SHA="a280825b334797cf677939db8cd5762c0392aedd0ca6415dbc1cd083f045e43c";
    static final String LABEL_SHA="1e140159496f7f932e4267b478e246bd60fbd526a7a67d3e12684a2978916420";
    static final long MODEL_SIZE=18027718,LABEL_SIZE=14995;
    static File model(File dir){return new File(dir,"discogs-reference.onnx");}
    static File labels(File dir){return new File(dir,"discogs-reference.json");}
    static void verify(File file,boolean isModel)throws IOException{
        long size=isModel?MODEL_SIZE:LABEL_SIZE;
        if(!file.isFile()||file.length()!=size)throw new IOException("Missing or incompatible "+(isModel?"model":"metadata")+". Use the exact official file.");
        try(InputStream in=new FileInputStream(file)){
            MessageDigest md=MessageDigest.getInstance("SHA-256");byte[] buf=new byte[65536];int n;long total=0;
            while((n=in.read(buf))!=-1){total+=n;if(total>size)throw new IOException("File changed");md.update(buf,0,n);}
            if(total!=size||!AudioProbe.hex(md.digest()).equals(isModel?MODEL_SHA:LABEL_SHA))throw new IOException("SHA-256 mismatch: this is not the validated official "+(isModel?"model":"metadata")+".");
        }catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    static void install(InputStream src,File dir,boolean isModel)throws Exception{
        File dst=isModel?model(dir):labels(dir);long expected=isModel?MODEL_SIZE:LABEL_SIZE;
        File tmp=File.createTempFile("genre-import-",".tmp",dir);
        try{
            try(InputStream in=src;OutputStream out=new BufferedOutputStream(new FileOutputStream(tmp))){
                byte[] b=new byte[65536];int n;long count=0;
                while((n=in.read(b))!=-1){count+=n;if(count>expected)throw new IOException("File is larger than the pinned official model or metadata.");out.write(b,0,n);}
            }
            verify(tmp,isModel);
            if(!isModel)classes(tmp);
            Files.move(tmp.toPath(),dst.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{tmp.delete();}
    }
    static List<String> classes(File file)throws Exception{
        verify(file,false);
        JSONObject root=new JSONObject(new String(Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.UTF_8));
        JSONArray a=root.getJSONArray("classes");if(a.length()!=400)throw new IOException("Expected 400 label classes.");
        ArrayList<String> rows=new ArrayList<>();HashSet<String> unique=new HashSet<>();
        for(int i=0;i<a.length();i++){String s=a.getString(i);if(!s.contains("---")||!unique.add(s))throw new IOException("Invalid label taxonomy.");rows.add(s);}
        return Collections.unmodifiableList(rows);
    }
}
