package dev.sightline;

import java.util.Arrays;

/**
 * At a stable, uncapped view compare one optional path against its fallback.
 * Use A-B-B-A windows to reduce time drift. Two independent regressions are
 * required before backing off. The evidence belongs to one scene category.
 */
final class BenefitProbe {
    private final long[] samples=new long[48];
    private final long[] score=new long[4];
    private final int[] losses=new int[8];
    private int disabled,tested,bit=1,age,window,index,warm,allowed,cycle;
    private boolean testing;
    int tested(){return tested;}
    int disabled(){return disabled;}
    void interrupt() { testing=false;age=window=index=0; }
    void reset() { disabled=tested=cycle=allowed=0;bit=1;Arrays.fill(losses,0);interrupt(); }
    int test(long dt,boolean stable,int eligible) {
        if (allowed!=eligible) { interrupt();allowed=eligible; }
        if (!stable || dt<500_000 || dt>100_000_000 || eligible==0) {
            interrupt();
            return disabled;
        }
        if (!testing) {
            if (++age<(cycle==0?384:144)) return disabled;
            age=0;
            int mask=eligible&~disabled;
            if (mask==0) return disabled;
            for (int k=0;k<8 && (bit&mask)==0;k++) advance();
            testing=true;
            warm=12;
        } else if (warm>0) warm--;
        else {
            samples[index++]=dt;
            if (index==samples.length) {
                Arrays.sort(samples);
                // Trim extreme outliers but keep the usual slow shadow/tick frames.
                long total=0;
                for (int i=2;i<46;i++) total+=samples[i];
                score[window++]=total/44;
                warm=12;index=0;
                if (window==4) {
                    long enabled=score[0]+score[3], bypass=score[1]+score[2];
                    int i=Integer.numberOfTrailingZeros(bit);
                    // Both ends must agree. If the scene drifted, keep the old decision.
                    boolean lose=enabled>bypass*1.065 && score[0]>score[1]*1.035 && score[3]>score[2]*1.035;
                    if (lose && ++losses[i]>=2) disabled|=bit;
                    if (!lose) losses[i]=0;
                    tested++;
                    if (!lose || losses[i]>=2) advance();
                    interrupt();
                    if (++cycle>=8) cycle=0;
                }
            }
        }
        return disabled | (testing && (window==1 || window==2) ? bit : 0);
    }
    private void advance(){ bit=bit==128?1:bit<<1; }
}