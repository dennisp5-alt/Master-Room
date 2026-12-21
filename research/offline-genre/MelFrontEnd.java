import java.io.*;
import java.nio.*;
import java.nio.file.*;

/** Pure Java offline research front-end, 16 kHz analysis samples only.
 * No imports from Master Room, no mutation of caller buffers. */
public final class MelFrontEnd {
    static final int N=512,B=96,HOP=256,T=128,SAMPLES=(T-1)*HOP+N;
    final double[] win=new double[N];
    final double[][] bank=new double[B][N/2+1];
    static double mel(double f){return f<1000?f/(200.0/3):15+Math.log(f/1000)/(Math.log(6.4)/27);}
    static double hz(double m){return m<15?m*(200.0/3):1000*Math.exp((m-15)*Math.log(6.4)/27);}
    MelFrontEnd(){
        for(int i=0;i<N;i++)win[i]=.5-.5*Math.cos(2*Math.PI*i/(N-1));
        double[] edge=new double[B+2];
        for(int j=0;j<edge.length;j++)edge[j]=hz(mel(8000)*j/(B+1));
        for(int b=0;b<B;b++)for(int k=0;k<=N/2;k++){
            double f=k*16000.0/N,a=edge[b],c=edge[b+1],d=edge[b+2];
            bank[b][k]=Math.max(0,Math.min((f-a)/(c-a),(d-f)/(d-c)))*2/(d-a);
        }
    }
    static void fft(double[] r,double[] im){
        for(int i=1,j=0;i<N;i++){
            int bit=N>>1;for(;(j&bit)!=0;bit>>=1)j^=bit;j^=bit;
            if(i<j){double t=r[i];r[i]=r[j];r[j]=t;t=im[i];im[i]=im[j];im[j]=t;}
        }
        for(int size=2;size<=N;size<<=1){
            double a=-2*Math.PI/size,wr0=Math.cos(a),wi0=Math.sin(a);
            for(int k=0;k<N;k+=size){double wr=1,wi=0;
                for(int j=0;j<size/2;j++){
                    int l=k+j,h=l+size/2;
                    double tr=wr*r[h]-wi*im[h],ti=wr*im[h]+wi*r[h];
                    r[h]=r[l]-tr;im[h]=im[l]-ti;r[l]+=tr;im[l]+=ti;
                    double old=wr;wr=wr*wr0-wi*wi0;wi=old*wi0+wi*wr0;
                }
            }
        }
    }
    float[] patch(float[] samples){
        if(samples.length!=SAMPLES)throw new IllegalArgumentException("Full patch only");
        for(float v:samples)if(!Float.isFinite(v))throw new IllegalArgumentException("Nonfinite");
        float[] out=new float[T*B];double[] r=new double[N],im=new double[N],p=new double[N/2+1];
        for(int t=0;t<T;t++){
            for(int i=0;i<N;i++){r[i]=samples[t*HOP+i]*win[i];im[i]=0;}
            fft(r,im);
            for(int k=0;k<p.length;k++)p[k]=r[k]*r[k]+im[k]*im[k];
            for(int b=0;b<B;b++){double e=0;for(int k=0;k<p.length;k++)e+=bank[b][k]*p[k];
                out[t*B+b]=(float)Math.log10(1+10000*e);
            }
        }
        return out;
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=2)throw new IllegalArgumentException("input.f32 output.f32");
        byte[] bytes=Files.readAllBytes(Path.of(args[0]));if(bytes.length%(SAMPLES*4)!=0)throw new IllegalArgumentException("Bad length");
        FloatBuffer in=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        ByteBuffer out=ByteBuffer.allocate(bytes.length/(SAMPLES*4)*T*B*4).order(ByteOrder.LITTLE_ENDIAN);
        MelFrontEnd m=new MelFrontEnd();float[] buf=new float[SAMPLES];
        while(in.hasRemaining()){in.get(buf);int hash=java.util.Arrays.hashCode(buf);for(float v:m.patch(buf))out.putFloat(v);if(hash!=java.util.Arrays.hashCode(buf))throw new AssertionError("Input changed");}
        Files.write(Path.of(args[1]),out.array());
    }
}
