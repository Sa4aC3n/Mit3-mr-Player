package com.omniplayer.app;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.UnstableApi;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Real-time Software PCM Audio DSP Processor for Mit3'mr Player.
 * Processes decoded 16-bit PCM audio samples directly inside ExoPlayer's audio pipeline:
 * 1. 10-Band ISO Octave Biquad Peaking Equalizer (31Hz .. 16kHz) + Preamp (-12dB .. +12dB)
 * 2. Dynamic RMS Volume Normalizer + 500% Software Amplifier (+14 dB) + Soft-Knee Limiter
 * 3. Phase 1 Futuristic DSP:
 *    - Live Vocal Isolator & Karaoke Mode ("off", "karaoke" Mid-Side cancellation with Bass keep, "voice" center extraction)
 *    - 8D Spatial Binaural Audio ("8d" 360-degree LFO panner + Haas ITD delay) & Pharaonic Temple Acoustics ("temple" multi-tap reverb)
 *    - Smart Silence Skipper Detector (real-time dBFS silence envelope & saved milliseconds counter)
 * 4. Phase 2 Live 8-Bar Frequency Energy Analyzer for the Pharaonic Holographic Visualizer
 */
@OptIn(markerClass = UnstableApi.class)
public final class DspAudioProcessor implements AudioProcessor {

    public static final int[] FREQS = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    public static final String VOCAL_OFF = "off";
    public static final String VOCAL_KARAOKE = "karaoke";
    public static final String VOCAL_VOICE = "voice";

    public static final String SPATIAL_OFF = "off";
    public static final String SPATIAL_8D = "8d";
    public static final String SPATIAL_TEMPLE = "temple";

    private AudioFormat inputAudioFormat = AudioFormat.NOT_SET;
    private AudioFormat outputAudioFormat = AudioFormat.NOT_SET;
    private ByteBuffer buffer = EMPTY_BUFFER;
    private ByteBuffer outputBuffer = EMPTY_BUFFER;
    private boolean inputEnded;

    // Core 10-Band EQ & Amplifier parameters
    private volatile boolean eqEnabled = false;
    private volatile double preampDb = 0.0;
    private final double[] bandGainsDb = new double[10];
    private volatile boolean normalizeEnabled = false;
    private volatile int amplifierPct = 100;

    // Phase 1 Futuristic DSP parameters
    private volatile String vocalMode = VOCAL_OFF;     // "off" | "karaoke" | "voice"
    private volatile String spatialMode = SPATIAL_OFF; // "off" | "8d" | "temple"
    private volatile boolean silenceSkipEnabled = false;

    // Silence Detection state
    private volatile boolean currentlyInSilence = false;
    private volatile double lastFrameRmsDb = -90.0;
    private long silentFramesSamples = 0;
    private volatile long savedSilenceMs = 0;

    // Biquad filter coefficients: [band][b0, b1, b2, a1, a2]
    private final double[][] coeffs = new double[10][5];
    private final boolean[] bandActive = new boolean[10];
    private double[][][] state = new double[2][10][2];
    private volatile boolean coeffsDirty = true;

    // Dynamic RMS normalizer envelope
    private double rmsEnvelope = 0.08;

    // Karaoke Low-Pass Bass preservation filter state (< 130 Hz) & Voice High-Pass state
    private double bassLpState = 0.0;
    private double voiceHpState = 0.0;

    // 8D Spatial Audio LFO phase & Haas Interaural Delay circular buffer
    private double spatialPhase = 0.0;
    private double[] haasBufferL = new double[64];
    private double[] haasBufferR = new double[64];
    private int haasWriteIdx = 0;

    // Pharaonic Temple Acoustics multi-tap reverb circular buffers
    private static final int REVERB_LEN = 8192; // ~170ms at 48kHz
    private double[] reverbBufL = new double[REVERB_LEN];
    private double[] reverbBufR = new double[REVERB_LEN];
    private int reverbIdx = 0;

    // Live 8-bar Visualizer levels (0..100)
    private final int[] vizBands = new int[8];

    public synchronized void setParameters(boolean eqOn, double preDb, double[] bands, boolean normOn, int ampPct) {
        this.eqEnabled = eqOn;
        this.preampDb = Math.max(-12.0, Math.min(12.0, preDb));
        if (bands != null) {
            for (int i = 0; i < Math.min(10, bands.length); i++) {
                this.bandGainsDb[i] = Math.max(-12.0, Math.min(12.0, bands[i]));
            }
        }
        this.normalizeEnabled = normOn;
        this.amplifierPct = Math.max(100, Math.min(500, ampPct));
        this.coeffsDirty = true;
    }

    public synchronized void setFuturisticDsp(String vocal, String spatial, boolean silenceSkip) {
        if (vocal != null) this.vocalMode = vocal;
        if (spatial != null) this.spatialMode = spatial;
        this.silenceSkipEnabled = silenceSkip;
        if (!silenceSkip) {
            this.currentlyInSilence = false;
            this.silentFramesSamples = 0;
        }
    }

    public String getVocalMode() { return vocalMode; }
    public String getSpatialMode() { return spatialMode; }
    public boolean isSilenceSkipEnabled() { return silenceSkipEnabled; }
    public boolean isCurrentlyInSilence() { return silenceSkipEnabled && currentlyInSilence; }
    public double getLastFrameRmsDb() { return lastFrameRmsDb; }
    public long getSavedSilenceMs() { return savedSilenceMs; }
    public void addSavedSilenceMs(long ms) { if (ms > 0) this.savedSilenceMs += ms; }

    public int[] getVisualizerBands() {
        int[] copy = new int[8];
        System.arraycopy(vizBands, 0, copy, 0, 8);
        return copy;
    }

    public boolean isDspActive() {
        return eqEnabled
                || normalizeEnabled
                || amplifierPct != 100
                || !VOCAL_OFF.equals(vocalMode)
                || !SPATIAL_OFF.equals(spatialMode)
                || silenceSkipEnabled;
    }

    @Override
    public AudioFormat configure(AudioFormat inputAudioFormat) throws UnhandledAudioFormatException {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw new UnhandledAudioFormatException(inputAudioFormat);
        }
        if (inputAudioFormat.channelCount < 1 || inputAudioFormat.channelCount > 8) {
            throw new UnhandledAudioFormatException(inputAudioFormat);
        }
        this.inputAudioFormat = inputAudioFormat;
        this.outputAudioFormat = inputAudioFormat;
        this.state = new double[inputAudioFormat.channelCount][10][2];
        this.outputBuffer = EMPTY_BUFFER;
        this.inputEnded = false;
        this.bassLpState = 0.0;
        this.voiceHpState = 0.0;
        this.currentlyInSilence = false;
        this.silentFramesSamples = 0;
        java.util.Arrays.fill(haasBufferL, 0.0);
        java.util.Arrays.fill(haasBufferR, 0.0);
        java.util.Arrays.fill(reverbBufL, 0.0);
        java.util.Arrays.fill(reverbBufR, 0.0);
        this.coeffsDirty = true;
        return outputAudioFormat;
    }

    @Override
    public boolean isActive() {
        return outputAudioFormat != AudioFormat.NOT_SET;
    }

    private synchronized void rebuildBiquadCoefficients(int sampleRate) {
        if (sampleRate <= 0) return;
        double nyquist = sampleRate * 0.48;
        double Q = 1.41421356;
        for (int i = 0; i < 10; i++) {
            double f0 = FREQS[i];
            double db = bandGainsDb[i];
            if (!eqEnabled || Math.abs(db) < 0.05 || f0 >= nyquist) {
                bandActive[i] = false;
                coeffs[i][0] = 1.0;
                coeffs[i][1] = coeffs[i][2] = coeffs[i][3] = coeffs[i][4] = 0.0;
                continue;
            }
            bandActive[i] = true;
            double A = Math.pow(10.0, db / 40.0);
            double w0 = 2.0 * Math.PI * f0 / sampleRate;
            double alpha = Math.sin(w0) / (2.0 * Q);
            double cosW0 = Math.cos(w0);

            double b0 = 1.0 + alpha * A;
            double b1 = -2.0 * cosW0;
            double b2 = 1.0 - alpha * A;
            double a0 = 1.0 + alpha / A;
            double a1 = -2.0 * cosW0;
            double a2 = 1.0 - alpha / A;

            coeffs[i][0] = b0 / a0;
            coeffs[i][1] = b1 / a0;
            coeffs[i][2] = b2 / a0;
            coeffs[i][3] = a1 / a0;
            coeffs[i][4] = a2 / a0;
        }
        coeffsDirty = false;
    }

    @Override
    public void queueInput(ByteBuffer inputBuffer) {
        int remaining = inputBuffer.remaining();
        if (remaining == 0) return;
        this.inputEnded = false;

        int sr = inputAudioFormat.sampleRate > 0 ? inputAudioFormat.sampleRate : 48000;
        if (coeffsDirty) {
            rebuildBiquadCoefficients(sr);
        }

        if (buffer.capacity() < remaining) {
            buffer = ByteBuffer.allocateDirect(remaining).order(ByteOrder.nativeOrder());
        } else {
            buffer.clear();
        }

        int channels = Math.max(1, inputAudioFormat.channelCount);
        int pos0 = inputBuffer.position();
        int totalShorts = remaining / 2;
        int frames = totalShorts / channels;

        // 1. Compute real-time frame RMS energy & Silence Detection + Live Visualizer spectrum
        double sumSq = 0.0;
        double lowEnergy = 0.0, midEnergy = 0.0, highEnergy = 0.0, sideEnergy = 0.0;
        double prevSample = 0.0, lpViz = 0.0;
        for (int i = 0; i < totalShorts; i++) {
            double s = inputBuffer.getShort(pos0 + i * 2) / 32768.0;
            sumSq += s * s;
            lpViz = 0.92 * lpViz + 0.08 * s;
            double diff = s - prevSample;
            prevSample = s;
            lowEnergy += lpViz * lpViz;
            highEnergy += diff * diff;
            midEnergy += (s - lpViz) * (s - lpViz);
            if (channels >= 2 && (i % 2 == 1)) {
                double sL = inputBuffer.getShort(pos0 + (i - 1) * 2) / 32768.0;
                sideEnergy += (sL - s) * (sL - s);
            }
        }
        double frameRms = totalShorts > 0 ? Math.sqrt(sumSq / totalShorts) : 0.0;
        this.lastFrameRmsDb = frameRms > 1e-6 ? (20.0 * Math.log10(frameRms)) : -96.0;

        // Update 8-bar Visualizer levels from real PCM sub-band energies
        updateVisualizerBars(totalShorts, lowEnergy, midEnergy, highEnergy, sideEnergy, frameRms);

        // Update Smart Silence Skipper state machine
        if (silenceSkipEnabled) {
            if (frameRms < 0.008) { // < -42 dBFS
                silentFramesSamples += frames;
                // Trigger silence acceleration after 250ms of continuous silence
                if (silentFramesSamples >= (sr / 4)) {
                    currentlyInSilence = true;
                }
            } else if (frameRms >= 0.013) { // >= -37.7 dBFS speech resumed
                silentFramesSamples = 0;
                currentlyInSilence = false;
            }
        } else {
            currentlyInSilence = false;
            silentFramesSamples = 0;
        }

        boolean bypassDsp = !eqEnabled
                && !normalizeEnabled
                && amplifierPct == 100
                && VOCAL_OFF.equals(vocalMode)
                && SPATIAL_OFF.equals(spatialMode);
        if (bypassDsp) {
            buffer.put(inputBuffer);
            buffer.flip();
            outputBuffer = buffer;
            return;
        }

        double linearPreamp = eqEnabled ? Math.pow(10.0, preampDb / 20.0) : 1.0;
        double linearAmp = amplifierPct / 100.0;
        double normGain = 1.0;
        if (normalizeEnabled) {
            if (frameRms > 0.002) {
                double alpha = frameRms > rmsEnvelope ? 0.18 : 0.03;
                rmsEnvelope = (1.0 - alpha) * rmsEnvelope + alpha * frameRms;
            }
            double targetRms = 0.16;
            normGain = Math.min(2.8, Math.max(0.6, targetRms / Math.max(0.015, rmsEnvelope)));
        }

        double totalLinearGain = linearPreamp * linearAmp * normGain;
        double bassLpAlpha = Math.min(0.25, (2.0 * Math.PI * 130.0) / sr);
        double voiceHpAlpha = Math.min(0.25, (2.0 * Math.PI * 180.0) / sr);
        double lfoStep = (2.0 * Math.PI * 0.14) / sr; // 8D rotation speed: 0.14 Hz

        // Process frame-by-frame
        for (int f = 0; f < frames; f++) {
            if (channels >= 2) {
                double xL = (inputBuffer.getShort() / 32768.0) * totalLinearGain;
                double xR = (inputBuffer.getShort() / 32768.0) * totalLinearGain;

                // Consume any extra surround channels if channelCount > 2
                double[] extra = null;
                if (channels > 2) {
                    extra = new double[channels - 2];
                    for (int c = 2; c < channels; c++) {
                        extra[c - 2] = (inputBuffer.getShort() / 32768.0) * totalLinearGain;
                    }
                }

                // A. Vocal Isolator / Karaoke DSP
                if (VOCAL_KARAOKE.equals(vocalMode)) {
                    double mid = 0.5 * (xL + xR);
                    double side = 0.5 * (xL - xR);
                    // Keep deep bass (< 130 Hz) from center channel so kick & bassline stay strong
                    bassLpState += bassLpAlpha * (mid - bassLpState);
                    xL = bassLpState + side * 1.35;
                    xR = bassLpState - side * 1.35;
                } else if (VOCAL_VOICE.equals(vocalMode)) {
                    double mid = 0.5 * (xL + xR);
                    double side = 0.5 * (xL - xR);
                    // High-pass out rumble (< 180 Hz) and emphasize center voice while attenuating side music
                    voiceHpState += voiceHpAlpha * (mid - voiceHpState);
                    double cleanVoice = (mid - voiceHpState) * 1.35;
                    xL = cleanVoice + side * 0.18;
                    xR = cleanVoice - side * 0.18;
                }

                // B. 10-Band Biquad Peaking Equalizer
                if (eqEnabled) {
                    double[][] stL = state[0];
                    double[][] stR = state[1];
                    for (int b = 0; b < 10; b++) {
                        if (!bandActive[b]) continue;
                        double[] c = coeffs[b];
                        double yL = c[0] * xL + stL[b][0];
                        stL[b][0] = c[1] * xL - c[3] * yL + stL[b][1];
                        stL[b][1] = c[2] * xL - c[4] * yL;
                        xL = yL;

                        double yR = c[0] * xR + stR[b][0];
                        stR[b][0] = c[1] * xR - c[3] * yR + stR[b][1];
                        stR[b][1] = c[2] * xR - c[4] * yR;
                        xR = yR;
                    }
                }

                // C. 8D Spatial Binaural Audio & Pharaonic Temple Acoustics
                if (SPATIAL_8D.equals(spatialMode)) {
                    spatialPhase += lfoStep;
                    if (spatialPhase > 2.0 * Math.PI) spatialPhase -= 2.0 * Math.PI;
                    double pan = Math.sin(spatialPhase); // -1 (Left) .. +1 (Right)
                    double depth = 0.82 + 0.18 * Math.cos(spatialPhase);

                    haasBufferL[haasWriteIdx] = xL;
                    haasBufferR[haasWriteIdx] = xR;
                    int delayL = pan > 0 ? (int) Math.round(pan * 22) : 0;
                    int delayR = pan < 0 ? (int) Math.round((-pan) * 22) : 0;
                    int idxL = (haasWriteIdx - delayL + 64) & 63;
                    int idxR = (haasWriteIdx - delayR + 64) & 63;
                    haasWriteIdx = (haasWriteIdx + 1) & 63;

                    double gainL = depth * (0.65 - 0.35 * pan);
                    double gainR = depth * (0.65 + 0.35 * pan);
                    double monoMix = 0.25 * (haasBufferL[idxL] + haasBufferR[idxR]);
                    xL = (haasBufferL[idxL] * 0.75 + monoMix) * gainL * 1.35;
                    xR = (haasBufferR[idxR] * 0.75 + monoMix) * gainR * 1.35;
                } else if (SPATIAL_TEMPLE.equals(spatialMode)) {
                    int tap1 = (reverbIdx - 1777 + REVERB_LEN) & (REVERB_LEN - 1); // ~37ms
                    int tap2 = (reverbIdx - 3511 + REVERB_LEN) & (REVERB_LEN - 1); // ~73ms
                    int tap3 = (reverbIdx - 5437 + REVERB_LEN) & (REVERB_LEN - 1); // ~113ms

                    double revL = 0.50 * reverbBufL[tap1] + 0.32 * reverbBufR[tap2] + 0.22 * reverbBufL[tap3];
                    double revR = 0.50 * reverbBufR[tap1] + 0.32 * reverbBufL[tap2] + 0.22 * reverbBufR[tap3];

                    reverbBufL[reverbIdx] = xL + revL * 0.42;
                    reverbBufR[reverbIdx] = xR + revR * 0.42;
                    reverbIdx = (reverbIdx + 1) & (REVERB_LEN - 1);

                    xL = xL * 0.84 + revL * 0.38;
                    xR = xR * 0.84 + revR * 0.38;
                }

                // D. Soft-knee brickwall limiter
                xL = softLimit(xL);
                xR = softLimit(xR);

                buffer.putShort(clampPcm(xL));
                buffer.putShort(clampPcm(xR));
                if (extra != null) {
                    for (double ex : extra) buffer.putShort(clampPcm(softLimit(ex)));
                }
            } else {
                // Mono stream
                double x = (inputBuffer.getShort() / 32768.0) * totalLinearGain;
                if (eqEnabled) {
                    double[][] st = state[0];
                    for (int b = 0; b < 10; b++) {
                        if (!bandActive[b]) continue;
                        double[] c = coeffs[b];
                        double y = c[0] * x + st[b][0];
                        st[b][0] = c[1] * x - c[3] * y + st[b][1];
                        st[b][1] = c[2] * x - c[4] * y;
                        x = y;
                    }
                }
                if (SPATIAL_TEMPLE.equals(spatialMode)) {
                    int tap1 = (reverbIdx - 1777 + REVERB_LEN) & (REVERB_LEN - 1);
                    int tap2 = (reverbIdx - 3511 + REVERB_LEN) & (REVERB_LEN - 1);
                    double rev = 0.55 * reverbBufL[tap1] + 0.35 * reverbBufL[tap2];
                    reverbBufL[reverbIdx] = x + rev * 0.40;
                    reverbIdx = (reverbIdx + 1) & (REVERB_LEN - 1);
                    x = x * 0.85 + rev * 0.35;
                }
                buffer.putShort(clampPcm(softLimit(x)));
            }
        }

        buffer.flip();
        outputBuffer = buffer;
    }

    private void updateVisualizerBars(int totalShorts, double lowE, double midE, double highE, double sideE, double rms) {
        if (totalShorts <= 0) return;
        double low = Math.sqrt(lowE / totalShorts);
        double mid = Math.sqrt(midE / totalShorts);
        double high = Math.sqrt(highE / totalShorts);
        double side = Math.sqrt(sideE / Math.max(1, totalShorts / 2));

        int[] targets = new int[]{
            toPct(low * 3.6),
            toPct((low * 0.7 + mid * 0.3) * 3.5),
            toPct(mid * 3.8),
            toPct((mid * 0.6 + rms * 0.4) * 3.6),
            toPct(rms * 3.7),
            toPct((mid * 0.5 + high * 0.5) * 4.5),
            toPct(high * 5.6),
            toPct((high * 0.6 + side * 0.4) * 4.8)
        };
        for (int i = 0; i < 8; i++) {
            vizBands[i] = (int) Math.round(vizBands[i] * 0.35 + targets[i] * 0.65);
        }
    }

    private static int toPct(double val) {
        if (val <= 0.002) return 4;
        return Math.max(4, Math.min(100, (int) Math.round(Math.pow(Math.min(1.0, val), 0.55) * 100.0)));
    }

    private static short clampPcm(double x) {
        int pcm = (int) Math.round(x * 32767.0);
        if (pcm > 32767) return 32767;
        if (pcm < -32768) return -32768;
        return (short) pcm;
    }

    /** Smooth hyperbolic-tangent soft limiter above 0.88 threshold. */
    public static double softLimit(double x) {
        double abs = Math.abs(x);
        if (abs <= 0.88) return x;
        double sign = x >= 0 ? 1.0 : -1.0;
        return sign * (0.88 + 0.115 * Math.tanh((abs - 0.88) / 0.115));
    }

    /**
     * Computes the target Android AudioManager STREAM_MUSIC hardware step (0..maxStreamVol)
     * for a continuous touch-gesture volume in [0.0, 1.0].
     * Uses ceiling so low percentages (1%..6%) stay at hardware step 1 while sub-step gain scales smoothly.
     */
    public static int computeHardwareVolumeStep(float normalizedVol, int maxStreamVol) {
        int max = Math.max(1, maxStreamVol);
        float clamped = Math.max(0f, Math.min(1f, normalizedVol));
        if (clamped <= 0.004f) return 0;
        return Math.max(1, Math.min(max, (int) Math.ceil(clamped * max)));
    }

    /**
     * Computes the continuous ExoPlayer sub-step gain multiplier (0.0..1.0) within the active hardware step
     * so that (hardwareStep / maxStreamVol) * subStepGain == normalizedVol with continuous 1% precision.
     */
    public static float computeSubStepAudioGain(float normalizedVol, int maxStreamVol) {
        int max = Math.max(1, maxStreamVol);
        float clamped = Math.max(0f, Math.min(1f, normalizedVol));
        int step = computeHardwareVolumeStep(clamped, max);
        if (step <= 0) return 0f;
        return Math.max(0f, Math.min(1f, (clamped * max) / (float) step));
    }

    @Override
    public void queueEndOfStream() {
        inputEnded = true;
    }

    @Override
    public ByteBuffer getOutput() {
        ByteBuffer out = outputBuffer;
        outputBuffer = EMPTY_BUFFER;
        return out;
    }

    @Override
    public boolean isEnded() {
        return inputEnded && outputBuffer == EMPTY_BUFFER;
    }

    @Override
    public void flush() {
        outputBuffer = EMPTY_BUFFER;
        inputEnded = false;
        bassLpState = 0.0;
        voiceHpState = 0.0;
        currentlyInSilence = false;
        silentFramesSamples = 0;
        java.util.Arrays.fill(haasBufferL, 0.0);
        java.util.Arrays.fill(haasBufferR, 0.0);
        java.util.Arrays.fill(reverbBufL, 0.0);
        java.util.Arrays.fill(reverbBufR, 0.0);
        if (inputAudioFormat != AudioFormat.NOT_SET) {
            state = new double[inputAudioFormat.channelCount][10][2];
        }
    }

    @Override
    public void reset() {
        flush();
        buffer = EMPTY_BUFFER;
        inputAudioFormat = AudioFormat.NOT_SET;
        outputAudioFormat = AudioFormat.NOT_SET;
    }
}
