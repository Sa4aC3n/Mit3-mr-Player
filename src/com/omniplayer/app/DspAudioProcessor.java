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
 * 1. 10-Band ISO Octave Biquad Peaking Equalizer (31Hz, 62Hz, 125Hz, 250Hz, 500Hz, 1kHz, 2kHz, 4kHz, 8kHz, 16kHz)
 * 2. Preamp Gain (-12 dB to +12 dB)
 * 3. Dynamic RMS Volume Normalizer (Dynaudnorm-style sliding window makeup gain)
 * 4. Software Amplifier up to 500% (+14 dB linear boost)
 * 5. Soft-Knee Brickwall Limiter (prevents hard digital clipping on boosted audio)
 */
@OptIn(markerClass = UnstableApi.class)
public final class DspAudioProcessor implements AudioProcessor {

    public static final int[] FREQS = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};

    private AudioFormat inputAudioFormat = AudioFormat.NOT_SET;
    private AudioFormat outputAudioFormat = AudioFormat.NOT_SET;
    private ByteBuffer buffer = EMPTY_BUFFER;
    private ByteBuffer outputBuffer = EMPTY_BUFFER;
    private boolean inputEnded;

    // Live DSP parameters (volatile / synchronized for lock-free real-time updates)
    private volatile boolean eqEnabled = false;
    private volatile double preampDb = 0.0;
    private final double[] bandGainsDb = new double[10];
    private volatile boolean normalizeEnabled = false;
    private volatile int amplifierPct = 100;

    // Biquad filter coefficients: [band][b0, b1, b2, a1, a2]
    private final double[][] coeffs = new double[10][5];
    private final boolean[] bandActive = new boolean[10];
    // Filter delay states: [channel][band][z1, z2]
    private double[][][] state = new double[2][10][2];
    private volatile boolean coeffsDirty = true;

    // Dynamic RMS normalizer envelope
    private double rmsEnvelope = 0.08;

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

    public boolean isDspActive() {
        return eqEnabled || normalizeEnabled || amplifierPct != 100;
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
        double Q = 1.41421356; // 1 octave bandwidth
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

        if (coeffsDirty && inputAudioFormat.sampleRate > 0) {
            rebuildBiquadCoefficients(inputAudioFormat.sampleRate);
        }

        if (buffer.capacity() < remaining) {
            buffer = ByteBuffer.allocateDirect(remaining).order(ByteOrder.nativeOrder());
        } else {
            buffer.clear();
        }

        boolean bypassAll = !eqEnabled && !normalizeEnabled && amplifierPct == 100;
        if (bypassAll) {
            buffer.put(inputBuffer);
            buffer.flip();
            outputBuffer = buffer;
            return;
        }

        int channels = Math.max(1, inputAudioFormat.channelCount);
        double linearPreamp = eqEnabled ? Math.pow(10.0, preampDb / 20.0) : 1.0;
        double linearAmp = amplifierPct / 100.0;

        // Optional Dynamic Normalizer gain computation on current frame
        double normGain = 1.0;
        if (normalizeEnabled) {
            int pos0 = inputBuffer.position();
            int sampleCount = remaining / 2;
            double sumSq = 0.0;
            for (int i = 0; i < sampleCount; i++) {
                double s = inputBuffer.getShort(pos0 + i * 2) / 32768.0;
                sumSq += s * s;
            }
            double frameRms = sampleCount > 0 ? Math.sqrt(sumSq / sampleCount) : 0.0;
            if (frameRms > 0.002) {
                double alpha = frameRms > rmsEnvelope ? 0.18 : 0.03;
                rmsEnvelope = (1.0 - alpha) * rmsEnvelope + alpha * frameRms;
            }
            double targetRms = 0.16; // ~ -16 dBFS
            normGain = Math.min(2.8, Math.max(0.6, targetRms / Math.max(0.015, rmsEnvelope)));
        }

        double totalLinearGain = linearPreamp * linearAmp * normGain;

        int ch = 0;
        while (inputBuffer.remaining() >= 2) {
            double x = inputBuffer.getShort() / 32768.0;
            x *= totalLinearGain;

            if (eqEnabled) {
                double[][] chState = state[ch];
                for (int b = 0; b < 10; b++) {
                    if (!bandActive[b]) continue;
                    double[] c = coeffs[b];
                    double[] st = chState[b];
                    double y = c[0] * x + st[0];
                    st[0] = c[1] * x - c[3] * y + st[1];
                    st[1] = c[2] * x - c[4] * y;
                    x = y;
                }
            }

            // Soft-knee brickwall limiter above 0.88 full-scale to prevent digital clipping
            x = softLimit(x);

            int pcm = (int) Math.round(x * 32767.0);
            if (pcm > 32767) pcm = 32767;
            else if (pcm < -32768) pcm = -32768;
            buffer.putShort((short) pcm);

            ch++;
            if (ch >= channels) ch = 0;
        }

        buffer.flip();
        outputBuffer = buffer;
    }

    /** Smooth hyperbolic-tangent soft limiter above 0.88 threshold. */
    public static double softLimit(double x) {
        double abs = Math.abs(x);
        if (abs <= 0.88) return x;
        double sign = x >= 0 ? 1.0 : -1.0;
        return sign * (0.88 + 0.115 * Math.tanh((abs - 0.88) / 0.115));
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
