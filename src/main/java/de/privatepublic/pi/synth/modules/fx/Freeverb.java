package de.privatepublic.pi.synth.modules.fx;


import java.util.Arrays;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;

public final class Freeverb implements IProcessor, Clearable {

	@SuppressWarnings("unused")
	private static final Logger log = LoggerFactory.getLogger(Freeverb.class);
	
//    private static final float muted = 0;
    private static final float fixedgain = 0.015f * 2;
    private static final float scalewet = 1f; // reduced to match scaledry 2→1 + FINAL_GAIN ×2 compensation
    private static final float scaledry = 1;
    private static final float scaledamp = 0.4f;
    private static final float scaleroom = 0.28f;
    private static final float offsetroom = 0.7f;
    private static final float initialroom = 0f;
    private static final float initialdamp = 0f;
    private static final float initialwet = 0f;
    private static final float initialdry = 1;//0;
    private static final float initialwidth = 1f;
//    private static final float initialmode = 0.0f;
//    private static final float freezemode = 0.5f;
    
    private float gain;
    private float roomsize, roomsize1;
    private float damp, damp1;
    private float wet, wet1, wet2;
    private float dry;
    private float width;
//    private float mode;
    private boolean dirty;
    // Tiny DC offset injected into comb/allpass feedback to prevent values from
    // decaying into IEEE 754 subnormal range (which causes 50-100× slowdown on x86).
    private static final float DC_OFFSET = 1.0E-25f;
    // Comb filters
    private int numcombs;
    private Comb[] combL;
    private Comb[] combR;
    // Allpass filters
    private int numallpasses;
    private Allpass[] allpassL;
    private Allpass[] allpassR;
    // pre-delay: a ring buffer on the mono input, up to 250 ms
    private final float[] preDelayLine = new float[(int) (0.25f * P.SAMPLE_RATE_HZ) + 1];
    private int preDelay, preDelayIdx;
    //scratch buffers
    private float[] inScratch = null;
    private float[] outScratchL = null;
    private float[] outScratchR = null;

    public Freeverb(float samplerate, int maxBufferSize) {
        setWet(initialwet);
        setRoomSize(initialroom);
        setDry(initialdry);
        setDamp(initialdamp);
        setWidth(initialwidth);
        P.reverbObject = this; // TODO Architecture!
        initialize(samplerate, maxBufferSize);
    }

    private void initialize(float samplerate, int maxBufferSize) {
        float freqscale = samplerate / P.SAMPLE_RATE_HZ;
        int stereospread = 23;

        /*
         * Init Comb filters
         */

        int combtuningL1 = (int) (freqscale * (1116));
        int combtuningR1 = (int) (freqscale * (1116 + stereospread));
        int combtuningL2 = (int) (freqscale * (1188));
        int combtuningR2 = (int) (freqscale * (1188 + stereospread));
        int combtuningL3 = (int) (freqscale * (1277));
        int combtuningR3 = (int) (freqscale * (1277 + stereospread));
        int combtuningL4 = (int) (freqscale * (1356));
        int combtuningR4 = (int) (freqscale * (1356 + stereospread));
        int combtuningL5 = (int) (freqscale * (1422));
        int combtuningR5 = (int) (freqscale * (1422 + stereospread));
        int combtuningL6 = (int) (freqscale * (1491));
        int combtuningR6 = (int) (freqscale * (1491 + stereospread));
        int combtuningL7 = (int) (freqscale * (1557));
        int combtuningR7 = (int) (freqscale * (1557 + stereospread));
        int combtuningL8 = (int) (freqscale * (1617));
        int combtuningR8 = (int) (freqscale * (1617 + stereospread));

        numcombs = 8;
        combL = new Comb[numcombs];
        combR = new Comb[numcombs];
        combL[0] = new Comb(combtuningL1);
        combR[0] = new Comb(combtuningR1);
        combL[1] = new Comb(combtuningL2);
        combR[1] = new Comb(combtuningR2);
        combL[2] = new Comb(combtuningL3);
        combR[2] = new Comb(combtuningR3);
        combL[3] = new Comb(combtuningL4);
        combR[3] = new Comb(combtuningR4);
        combL[4] = new Comb(combtuningL5);
        combR[4] = new Comb(combtuningR5);
        combL[5] = new Comb(combtuningL6);
        combR[5] = new Comb(combtuningR6);
        combL[6] = new Comb(combtuningL7);
        combR[6] = new Comb(combtuningR7);
        combL[7] = new Comb(combtuningL8);
        combR[7] = new Comb(combtuningR8);

        /*
         * Init Allpass filters
         */

        int allpasstuningL1 = (int) (freqscale * (556));
        int allpasstuningR1 = (int) (freqscale * (556 + stereospread));
        int allpasstuningL2 = (int) (freqscale * (441));
        int allpasstuningR2 = (int) (freqscale * (441 + stereospread));
        int allpasstuningL3 = (int) (freqscale * (341));
        int allpasstuningR3 = (int) (freqscale * (341 + stereospread));
        int allpasstuningL4 = (int) (freqscale * (225));
        int allpasstuningR4 = (int) (freqscale * (225 + stereospread));

        numallpasses = 4;
        allpassL = new Allpass[numallpasses];
        allpassR = new Allpass[numallpasses];
        allpassL[0] = new Allpass(allpasstuningL1);
        allpassR[0] = new Allpass(allpasstuningR1);
        allpassL[1] = new Allpass(allpasstuningL2);
        allpassR[1] = new Allpass(allpasstuningR2);
        allpassL[2] = new Allpass(allpasstuningL3);
        allpassR[2] = new Allpass(allpasstuningR3);
        allpassL[3] = new Allpass(allpasstuningL4);
        allpassR[3] = new Allpass(allpasstuningR4);

        for (int i = 0; i < numallpasses; i++) {
            allpassL[i].setfeedback(0.5f);
            allpassR[i].setfeedback(0.5f);
        }

        lines = new float[2 * numcombs + 2 * numallpasses + 1][];
        int k = 0;
        for (int i = 0; i < numcombs; i++) {
            lines[k++] = combL[i].buffer;
            lines[k++] = combR[i].buffer;
        }
        for (int i = 0; i < numallpasses; i++) {
            lines[k++] = allpassL[i].buffer;
            lines[k++] = allpassR[i].buffer;
        }
        lines[k] = preDelayLine;

        /*
         * Init scratch buffers
         */
        inScratch = new float[maxBufferSize];
        outScratchL = new float[maxBufferSize];
        outScratchR = new float[maxBufferSize];


        /*
         * Init other settings
         */

        

        /*
         * Prepare all buffers
         */
        dirty = true;
//        mute();
    }
    
    /**
     * Reads Amount, Size, Damp, Width and Pre-delay from {@link P}. Amount sets
     * wet = v² (format 9; before, v^0.7 gave the lower half little travel) and
     * dry = 1 − wet/2; Size and Damp take the room the
     * knob used to set with it (room = .15 + .9·Size: comb feedback .742–.994;
     * Damp = the comb damping, 0 bright … 1 dark), so a format-7 patch
     * migrated to Size = knob, Damp = 1 − .9·knob sounds as before.
     */
    public void updateSettings() {
    	final float val = P.VAL[P.REVERB_ONE_KNOB];
    	final float wet  = val * val;
    	// dry tracks inversely with wet across the full range so reverb adds
    	// character rather than loudness — avoids energy accumulation when wet
    	// was rising on top of a flat 1.0 dry through the bottom half of travel.
    	final float dry  = 1.0f - wet * 0.5f;
    	setDry(dry);
    	setWet(wet);
    	setRoomSize(0.15f + P.VAL[P.REVERB_SIZE] * 0.9f); // 1 → roomsize ≈ 0.994
    	setDamp(P.VAL[P.REVERB_DAMP]);
    	setWidth(P.VAL[P.REVERB_WIDTH]);
    	preDelay = Math.min(preDelayLine.length - 1, Math.round(preDelayMs(P.VAL[P.REVERB_PREDELAY]) / P.MILLIS_PER_SAMPLE_FRAME));
    }

    /** Pre-delay fader → ms: 250·v² (0 = none). */
    public static float preDelayMs(final float v) {
    	return 250f * v * v;
    }

    /** Size fader → the tail's RT60 in seconds, from the mean comb loop
     * (≈ 1366 samples) and its feedback; damping shortens the highs only. */
    public static float decaySeconds(final float size) {
    	final double g = (0.15 + size * 0.9) * scaleroom + offsetroom;
    	return (float) (-3.0 * 1366 / P.SAMPLE_RATE_HZ / Math.log10(g));
    }
    

    public void setRoomSize(float value) {
        roomsize = (value * scaleroom) + offsetroom;
        dirty = true;
    }

    public float getRoomSize() {
        return (roomsize - offsetroom) / scaleroom;
    }

    public void setDamp(float value) {
        damp = value * scaledamp;
        dirty = true;
    }

    public float getDamp() {
        return damp / scaledamp;
    }

    public void setWet(float value) {
        wet = value * scalewet;
        dirty = true;
    }

    public float getWet() {
        return wet / scalewet;
    }

    public void setDry(float value) {
        dry = value * scaledry;
        dirty = true;
    }

    public float getDry() {
        return dry / scaledry;
    }

    public void setWidth(float value) {
        width = value;
        dirty = true;
    }

    public float getWidth() {
        return width;
    }

//    public void process(final int buffersize, final float[] input, final float[][] outputs) {
//        if (dirty) {
//            update();
//            dirty = false;
//        }
//
//        final float[] outL = outputs[0];
//        final float[] outR = outputs[1];
//
//        final float again = gain *.5f;
//        for (int i = 0; i < buffersize; i++) {
//            inScratch[i] = input[i] * again;
//        }
//
//        for (int i = 0; i < numcombs; i++) {
//            combL[i].processMix(inScratch, outScratchL, buffersize);
//            combR[i].processMix(inScratch, outScratchR, buffersize);
//        }
//
//        for (int i = 0; i < numallpasses; i++) {
//        	allpassL[i].processReplace(outScratchL, outScratchL, buffersize);
//        	allpassR[i].processReplace(outScratchR, outScratchR, buffersize);
//        }
//
//        for (int i = 0; i < buffersize; i++) {
//        	final float in = input[i] * dry;
//        	final float outScratchLV = outScratchL[i];
//        	final float outScratchRV = outScratchR[i];
//        	outL[i] = outScratchLV * wet1 + outScratchRV * wet2 + in;
//        	outR[i] = outScratchRV * wet1 + outScratchLV * wet2 + in;
//        	outScratchL[i] = outScratchR[i] = 0; // clear for next round
//        }
//    }
    
    public void process(final int buffersize, final float[][] buffers) {
        if (dirty) {
            update();
            dirty = false;
        }
        
        final float[] inL, inR, outL, outR;

        inL = buffers[0];
        inR = buffers[1];
        outL = buffers[0];
        outR = buffers[1];

        final float again = gain / 2;
        if (preDelay == 0) {
            for (int i = 0; i < buffersize; i++) {
                inScratch[i] = (inL[i] + inR[i]) * again;
            }
        } else {
            final int len = preDelayLine.length;
            for (int i = 0; i < buffersize; i++) {
                preDelayLine[preDelayIdx] = (inL[i] + inR[i]) * again;
                int r = preDelayIdx - preDelay;
                if (r < 0) r += len;
                inScratch[i] = preDelayLine[r];
                if (++preDelayIdx == len) preDelayIdx = 0;
            }
        }

        for (int i = 0; i < numcombs; i++) {
            combL[i].processMix(inScratch, outScratchL, buffersize);
            combR[i].processMix(inScratch, outScratchR, buffersize);
        }

        for (int i = 0; i < numallpasses; i++) {
        	allpassL[i].processReplace(outScratchL, outScratchL, buffersize);
        	allpassR[i].processReplace(outScratchR, outScratchR, buffersize);
        }

        for (int i = 0; i < buffersize; i++) {
        	outL[i] = outScratchL[i] * wet1 + outScratchR[i] * wet2 + inL[i] * dry;
        	outR[i] = outScratchR[i] * wet1 + outScratchL[i] * wet2 + inR[i] * dry;
        	outScratchL[i] = outScratchR[i] = 0; // clear for next round
        }
    }

    public void reset(int skipped) {
        mute();
    }

    /** Empties the reverb tail (All Sound Off). Audio thread only. */
    public void clear() {
        mute();
    }

    private float[][] lines; // built in initialize()

    @Override
    public float[][] lines() {
        return lines;
    }

    @Override
    public void afterClear() {
        // as mute(): the buffers only
    }

    public boolean isInputRequired(boolean outputRequired) {
        return outputRequired;
    }

    private void mute() {
//        if (getmode() >= freezemode) {
//            return;
//        }

        for (int i = 0; i < numcombs; i++) {
            combL[i].mute();
            combR[i].mute();
        }
        for (int i = 0; i < numallpasses; i++) {
            allpassL[i].mute();
            allpassR[i].mute();
        }
        Arrays.fill(preDelayLine, 0);
    }

    private void update() {

        int i;

        wet1 = wet * (width / 2 + 0.5f);
        wet2 = wet * ((1 - width) / 2);

        roomsize1 = roomsize;
        damp1 = damp;
        gain = fixedgain;

        for (i = 0; i < numcombs; i++) {
            combL[i].setfeedback(roomsize1);
            combR[i].setfeedback(roomsize1);
        }

        for (i = 0; i < numcombs; i++) {
            combL[i].setdamp(damp1);
            combR[i].setdamp(damp1);
        }
    }

//    public void setMode(float value) {
//        mode = value;
//        update();
//    }
//
//    public float getMode() {
//        if (mode >= freezemode) {
//            return 1;
//        } else {
//            return 0;
//        }
//    }
    private class Comb {

        float feedback;
        float filterstore = 0;
        float damp1;
        float damp2;
        float[] buffer;
        int bufsize;
        int bufidx = 0;

        public Comb(int size) {
            buffer = new float[size];
            bufsize = size;
        }

        public void processMix(float inputs[], float outputs[], int buffersize) {
            for (int i = 0; i < buffersize; i++) {
                float output = buffer[bufidx];
                filterstore = (output * damp2) + (filterstore * damp1) + DC_OFFSET;
                buffer[bufidx] = inputs[i] + (filterstore * feedback);

                if (++bufidx >= bufsize) {
                    bufidx = 0;
                }

                outputs[i] += output;

            }
        }

//        public void processReplace(float inputs[], float outputs[], int from, int to, int channels) {
//
//            for (int c = 0; c < channels; c++) {
//                for (int i = from + c; i < to; i += channels) {
//
//
//
//                    float output = buffer[bufidx];
//
//                    //undenormalise(output);
//                    if (output > 0.0) {
//                        if (output < 1.0E-10) {
//                            output = 0;
//                        }
//                    }
//                    if (output < 0.0) {
//                        if (output > -1.0E-10) {
//                            output = 0;
//                        }
//                    }
//
//                    filterstore = (output * damp2) + (filterstore * damp1);
//                    //undenormalise(filterstore);
//                    if (filterstore > 0.0) {
//                        if (filterstore < 1.0E-10) {
//                            filterstore = 0;
//                        }
//                    }
//                    if (filterstore < 0.0) {
//                        if (filterstore > -1.0E-10) {
//                            filterstore = 0;
//                        }
//                    }
//
//                    buffer[bufidx] = inputs[i] + (filterstore * feedback);
//
//                    if (++bufidx >= bufsize) {
//                        bufidx = 0;
//                    }
//
//                    outputs[i] = output;
//
//                }
//            }
//        }
//        public void setbuffer(float[] buf, int size) {
//            buffer = buf;
//            bufsize = size;
//        }

        public void mute() {
            Arrays.fill(buffer, 0);
        }

        public void setdamp(float val) {
            damp1 = val;
            damp2 = 1 - val;
        }

//        public float getdamp() {
//            return damp1;
//        }

        public void setfeedback(float val) {
            feedback = val;
        }

//        public float getfeedback() {
//            return feedback;
//        }
    }

    private class Allpass {

        float feedback;
        float[] buffer;
        int bufsize;
        int bufidx = 0;

        public Allpass(int size) {
            buffer = new float[size];
            bufsize = size;
        }

//        public void setbuffer(float[] buf, int size) {
//            buffer = buf;
//            bufsize = size;
//        }

        public void mute() {
            Arrays.fill(buffer, 0);
        }

        public void setfeedback(float value) {
            feedback = value;
        }

//        public float getfeedback() {
//            return feedback;
//        }

        public void processReplace(float inputs[], float outputs[], int buffersize) {
            for (int i = 0; i < buffersize; i++) {
                float bufout = buffer[bufidx];
                float input = inputs[i];
                outputs[i] = -input + bufout;
                buffer[bufidx] = input + (bufout * feedback) + DC_OFFSET;
                if (++bufidx >= bufsize) {
                    bufidx = 0;
                }
            }

        }
//        public void processMix(float inputs[], float outputs[], int from, int to, int channels) {
//            for (int c = 0; c < channels; c++) {
//                for (int i = from + c; i < to; i += channels) {
//
//                    float bufout = buffer[bufidx];
//
//                    //undernormalise
//                    if (bufout > 0.0) {
//                        if (bufout < 1.0E-10) {
//                            bufout = 0;
//                        }
//                    }
//                    if (bufout < 0.0) {
//                        if (bufout > -1.0E-10) {
//                            bufout = 0;
//                        }
//                    }
//
//                    float input = inputs[i];
//                    outputs[i] += -input + bufout;
//                    buffer[bufidx] = input + bufout * feedback;
//                    if (++bufidx >= bufsize) {
//                        bufidx = 0;
//                    }
//                }
//            }
//        }
    }
}