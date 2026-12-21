package com.dennis.masterroom.genretrial;

import android.app.Activity;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.content.*;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.net.Uri;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final AtomicBoolean cancel=new AtomicBoolean();
    private boolean busy=false, analysing=false;
    private Uri sourceUri;
    private String sourceName="", report="";
    private File modelDir;
    private TextView status,modelStatus,sourceStatus,output;
    private EditText intent;
    private Button modelButton,labelButton,sourceButton,analyseButton,cancelButton,copyButton;
    private static final int MODEL=101,LABELS=102,WAV=103;
    private final int fg=Color.rgb(232,240,244), muted=Color.rgb(169,185,195), accent=Color.rgb(95,207,201);

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        modelDir=new File(getFilesDir(),"verified-model");modelDir.mkdirs();
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);
        LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(dp(18),dp(20),dp(18),dp(24));body.setBackgroundColor(Color.rgb(17,24,34));
        scroll.addView(body);setContentView(scroll);
        TextView title=label("Master Room\nGenre Research",28,fg);title.setTypeface(Typeface.DEFAULT,Typeface.BOLD);body.addView(title);
        body.addView(label("0.8.1 trial • offline • advisory only",15,accent));
        body.addView(label("1. Import the verified reference model",20,fg));
        modelStatus=label("",15,muted);body.addView(modelStatus);
        modelButton=button(body,"Import ONNX model",()->pick(MODEL));
        labelButton=button(body,"Import matching JSON labels",()->pick(LABELS));
        body.addView(label("Files must match the pinned Discogs-EffNet model. For personal, non-commercial research.",14,muted));
        body.addView(label("2. Choose original recording",20,fg));
        sourceStatus=label("No recording selected",15,muted);body.addView(sourceStatus);
        sourceButton=button(body,"Select PCM WAV",()->pick(WAV));
        intent=new EditText(this);intent.setTextColor(fg);intent.setHintTextColor(muted);intent.setHint("Intended style (optional, report only)");intent.setSingleLine(false);intent.setMaxLines(3);body.addView(intent);
        body.addView(label("3. Analyse and compare",20,fg));
        analyseButton=button(body,"Analyse recording",this::analyse);
        cancelButton=button(body,"Cancel analysis",()->{cancel.set(true);status.setText("Cancelling after current operation…");cancelButton.setEnabled(false);});
        status=label("Select your files to begin.",15,accent);body.addView(status);
        copyButton=button(body,"Copy research report",()->{
            if(!report.isEmpty()){ClipboardManager cm=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);cm.setPrimaryClip(ClipData.newPlainText("Genre research report",report));Toast.makeText(this,"Report copied",Toast.LENGTH_SHORT).show();}
        });
        output=label("No analysis yet.",14,fg);output.setTextIsSelectable(true);body.addView(output);
        refresh();
    }
    private int dp(int x){return Math.round(x*getResources().getDisplayMetrics().density);}
    private TextView label(String s,int sp,int color){TextView v=new TextView(this);v.setText(s);v.setTextColor(color);v.setTextSize(sp);v.setPadding(0,dp(9),0,dp(4));return v;}
    private Button button(LinearLayout body,String text,Runnable action){
        Button b=new Button(this);b.setText(text);b.setAllCaps(false);b.setTextSize(16);b.setTextColor(fg);
        GradientDrawable bg=new GradientDrawable();bg.setColor(Color.rgb(40,58,72));bg.setCornerRadius(dp(10));bg.setStroke(dp(1),Color.rgb(67,112,121));b.setBackground(bg);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(51));p.topMargin=dp(7);p.bottomMargin=dp(3);body.addView(b,p);b.setOnClickListener(v->action.run());return b;
    }
    private void enable(Button b,boolean yes){b.setEnabled(yes);b.setAlpha(yes?1f:0.42f);}
    private void refresh(){
        boolean m=VerifiedFiles.model(modelDir).length()==VerifiedFiles.MODEL_SIZE,l=VerifiedFiles.labels(modelDir).length()==VerifiedFiles.LABEL_SIZE;
        modelStatus.setText("Model: "+(m?"imported":"not imported")+"\nLabels: "+(l?"imported":"not imported")+"\nSHA-256 rechecked at analysis.");
        sourceStatus.setText(sourceUri==null?"No recording selected":sourceName);
        enable(modelButton,!busy);enable(labelButton,!busy);enable(sourceButton,!busy);enable(analyseButton,!busy&&m&&l&&sourceUri!=null);enable(cancelButton,busy&&analysing&&!cancel.get());enable(copyButton,!busy&&!report.isEmpty());intent.setEnabled(!busy);
    }
    private void pick(int req){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivityForResult(i,req);}catch(ActivityNotFoundException e){status.setText("No document picker is available.");}
    }
    private String name(Uri u){
        try(Cursor c=getContentResolver().query(u,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(c!=null&&c.moveToFirst()){String n=c.getString(0);if(n!=null)return n;}
        }catch(Exception ignored){}
        return "Selected recording";
    }
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(result!=RESULT_OK||data==null||data.getData()==null||busy)return;
        Uri u=data.getData();
        if(req==WAV){sourceUri=u;sourceName=name(u);report="";output.setText("No analysis yet.");status.setText("Original selected read-only.");refresh();return;}
        if(req!=MODEL&&req!=LABELS)return;
        busy=true;analysing=false;report="";output.setText("No analysis yet.");status.setText("Checking official file checksum…");refresh();
        worker.submit(()->{
            try(InputStream in=getContentResolver().openInputStream(u)){
                if(in==null)throw new IOException("Unable to open selected file.");
                VerifiedFiles.install(in,modelDir,req==MODEL);
                finishWork("Verified "+(req==MODEL?"model":"labels")+" imported.",null);
            }catch(Exception e){finishWork("Import failed: "+message(e),null);}
        });
    }
    private void analyse(){
        if(busy||sourceUri==null)return;
        Uri u=sourceUri;String n=sourceName,style=intent.getText().toString().trim();
        busy=true;analysing=true;cancel.set(false);report="";output.setText("Analysing…");status.setText("Opening source read-only…");refresh();
        worker.submit(()->{
            try{
                ParcelFileDescriptor fd=getContentResolver().openFileDescriptor(u,"r");
                if(fd==null)throw new IOException("Unable to open file.");
                try(ParcelFileDescriptor.AutoCloseInputStream in=new ParcelFileDescriptor.AutoCloseInputStream(fd)){
                    AudioProbe source=new AudioProbe(in.getChannel());
                    String result=GenreEngine.run(source,modelDir,n,style,cancel::get,s->runOnUiThread(()->{if(!isDestroyed()&&!cancel.get())status.setText(s);}));
                    if(cancel.get())finishWork("Analysis cancelled.",null);else finishWork("Analysis complete. Review the evidence.",result);
                }
            }catch(Exception e){
                if(cancel.get())finishWork("Analysis cancelled.",null);
                else finishWork("Analysis failed — diagnostic below.", "MASTER ROOM GENRE RESEARCH 0.8.1 — FAILED ANALYSIS\nNo genre or mastering recommendation.\nRecording: "+n+"\nDevice: "+android.os.Build.MANUFACTURER+" "+android.os.Build.MODEL+" | Android "+android.os.Build.VERSION.RELEASE+" | ABI "+java.util.Arrays.toString(android.os.Build.SUPPORTED_ABIS)+"\nRuntime: ONNX Runtime Android 1.22.0 CPU\nError: "+message(e)+"\nOriginal opened read-only; no audio processing. Source checksum completion not claimed.\nCopy this diagnostic for investigation.");
            }
        });
    }
    private String message(Exception e){return e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}
    private void finishWork(String msg,String text){runOnUiThread(()->{if(isDestroyed())return;busy=false;analysing=false;report=text==null?"":text;status.setText(msg);output.setText(text==null?"No report produced.":text);refresh();});}
    @Override protected void onDestroy(){cancel.set(true);worker.shutdownNow();super.onDestroy();}
}
