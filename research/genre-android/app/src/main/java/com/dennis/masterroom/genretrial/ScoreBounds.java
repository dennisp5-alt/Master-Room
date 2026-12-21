package com.dennis.masterroom.genretrial;

import java.io.IOException;
import java.util.Locale;

/** Only a tiny absolute endpoint-rounding tolerance for the pinned final sigmoid.
 * No recalibration, normalization, or repair of nonfinite/materially invalid results. */
final class ScoreBounds {
    static final double ENDPOINT_TOLERANCE=1e-6;
    static final int CLASS_COUNT=400;
    static final class Audit {
        int rows,adjusted,belowZero,aboveOne;
        double rawMin=Double.POSITIVE_INFINITY,rawMax=Double.NEGATIVE_INFINITY,maxAdjustment;
        /** Validate the entire row before changing any value or committing its audit. */
        float[] accept(float[] raw)throws IOException{
            if(raw==null||raw.length!=CLASS_COUNT)throw new IOException("Wrong model output length: "+(raw==null?"null":raw.length)+" (expected 400)");
            double lo=Double.POSITIVE_INFINITY,hi=Double.NEGATIVE_INFINITY;
            int below=0,above=0;double adjustment=0;
            for(int i=0;i<raw.length;i++){
                float v=raw[i];
                if(!Float.isFinite(v)||(double)v < -ENDPOINT_TOLERANCE||(double)v > 1.0+ENDPOINT_TOLERANCE){
                    throw new IOException(String.format(Locale.ROOT,"Invalid sigmoid score: class index %d (zero-based), value %s, bits 0x%08x; allowed endpoint round-off %.1e. No recommendation.",i,Float.toString(v),Float.floatToRawIntBits(v),ENDPOINT_TOLERANCE));
                }
                lo=Math.min(lo,v);hi=Math.max(hi,v);
                if(v<0){below++;adjustment=Math.max(adjustment,-(double)v);}
                else if(v>1){above++;adjustment=Math.max(adjustment,(double)v-1);}
            }
            // Preserve every valid in-range value exactly; copy only if a rounding correction is needed.
            float[] result=raw;
            if(below+above>0){
                result=raw.clone();
                for(int i=0;i<result.length;i++){
                    if(result[i]<0)result[i]=0f;
                    else if(result[i]>1)result[i]=1f;
                }
            }
            rows++;adjusted+=below+above;belowZero+=below;aboveOne+=above;
            rawMin=Math.min(rawMin,lo);rawMax=Math.max(rawMax,hi);
            maxAdjustment=Math.max(maxAdjustment,adjustment);
            return result;
        }
        String report(){
            return String.format(Locale.ROOT,"Raw sigmoid range %.9g to %.9g; %d/%d values adjusted at endpoints (below 0: %d; above 1: %d; max adjustment %.9g; tolerance %.1e). Finite and materially valid scores only. In-range values unchanged.",rawMin,rawMax,adjusted,rows*CLASS_COUNT,belowZero,aboveOne,maxAdjustment,ENDPOINT_TOLERANCE);
        }
    }
}
