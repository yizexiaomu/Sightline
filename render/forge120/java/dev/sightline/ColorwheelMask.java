package dev.sightline;

import java.util.Arrays;
import java.util.BitSet;

/** One bit per source row. The first ten uints are reserved for the indirect command and its input. */
final class ColorwheelMask {
    static final int MIN_ROWS=128, MAX_ROWS=4096, MIN_RUNS=16, HEADER=10;
    int[] data = new int[0];
    int runs, visible;

    void begin(int count) {
        int length=HEADER+((count+31)>>>5);
        if (data.length!=length) data=new int[length];
        else Arrays.fill(data, HEADER,length,0);
        data[5]=count;
    }

    void show(int i) { data[HEADER+(i>>>5)] |= 1<<(i&31); }

    void finish() {
        int carry=0, n=0, starts=0;
        for (int i=HEADER;i<data.length;i++) {
            int bits=data[i];
            starts+=Integer.bitCount(bits & ~((bits<<1)|carry));
            n+=Integer.bitCount(bits);
            carry=bits>>>31;
        }
        visible=n;
        runs=starts;
    }

    boolean matches(int[] previous) {
        return data.length==previous.length && Arrays.equals(data,HEADER,data.length,previous,HEADER,previous.length);
    }

    int[] snapshot(int[] previous) {
        if (data.length!=previous.length) previous=new int[data.length];
        System.arraycopy(data,HEADER,previous,HEADER,data.length-HEADER);
        return previous;
    }

    /** Only needed for the small-batch fallback or dirty-row patches on a cached gather. */
    int[] expand(int[] spans) {
        if (spans.length<2*runs) spans=new int[Math.max(2*runs,spans.length*2)];
        int from=0;
        for (int i=0;i<runs;i++) {
            int first=next(from,0);
            from=next(first,-1);
            spans[2*i]=first;
            spans[2*i+1]=from-first;
        }
        return spans;
    }

    static boolean fragmented(BitSet pending,int[] spans,int used) {
        if (pending.cardinality()<MIN_RUNS) return false;
        int next=pending.nextSetBit(0), touched=0;
        for (int i=0;i<used && next>=0;i+=2) {
            int first=spans[i], end=first+spans[i+1];
            if (next<first) next=pending.nextSetBit(first);
            if (next<0) break;
            if (next<end) {
                if (++touched>=MIN_RUNS) return true;
                next=pending.nextSetBit(end);
            }
        }
        return false;
    }

    private int next(int from,int invert) {
        int i=HEADER+(from>>>5);
        if (i>=data.length) return data[5];
        int word=(data[i]^invert)&(-1<<(from&31));
        while (word==0) {
            if (++i>=data.length) return data[5];
            word=data[i]^invert;
        }
        return ((i-HEADER)<<5)+Integer.numberOfTrailingZeros(word);
    }
}
