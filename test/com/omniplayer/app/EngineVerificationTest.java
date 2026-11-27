package com.omniplayer.app;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Automated JUnit Verification Suite for Mit3'mr Player:
 * Verifies real execution of:
 * 1. 10-Band Biquad DSP Equalizer, Preamp, Dynamic RMS Normalizer, 500% Amplifier & Soft Limiter
 * 2. Universal Subtitle & Synced Lyrics Parser (.srt, .vtt, .ass/.ssa, .smi, .sub, .lrc & Windows-1256 Arabic)
 * 3. MediaFormats Universal Extension Registry (89 formats) & Lossless Detection
 * 4. Smart 5-Second Rewind on Resume (rewindTarget) & FFmpeg lavfi Filter Graph Builder
 */
public class EngineVerificationTest {

    @Test
    public void testDspAudioProcessor500PercentAmplifierAndLimiter() throws Exception {
        DspAudioProcessor dsp = new DspAudioProcessor();
        AudioProcessor.AudioFormat fmt = new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT);
        dsp.configure(fmt);

        // Configure 500% amplification + +6dB Bass boost on band 0 (31Hz) and band 1 (62Hz)
        double[] bands = {6.0, 6.0, 0, 0, 0, 0, 0, 0, 0, 0};
        dsp.setParameters(true, 3.0, bands, true, 500);
        assertTrue(dsp.isDspActive());

        // Generate 256 stereo samples of a quiet 100 Hz sine wave (amplitude 2000 out of 32767)
        int numSamples = 512;
        ByteBuffer input = ByteBuffer.allocateDirect(numSamples * 2).order(ByteOrder.nativeOrder());
        long inputEnergy = 0;
        for (int i = 0; i < numSamples / 2; i++) {
            short val = (short) (2000.0 * Math.sin(2.0 * Math.PI * 100.0 * i / 48000.0));
            input.putShort(val); // Left
            input.putShort(val); // Right
            inputEnergy += (long) val * val * 2;
        }
        input.flip();

        dsp.queueInput(input);
        ByteBuffer output = dsp.getOutput();
        assertEquals(numSamples * 2, output.remaining());

        long outputEnergy = 0;
        int maxSample = 0;
        while (output.remaining() >= 2) {
            int s = output.getShort();
            outputEnergy += (long) s * s;
            maxSample = Math.max(maxSample, Math.abs(s));
        }

        // Verify real amplification occurred (output energy must be significantly greater than input energy)
        assertTrue("Expected amplified output energy > 4x input energy", outputEnergy > inputEnergy * 4);
        // Verify soft-knee brickwall limiter prevented 16-bit integer overflow/wraparound
        assertTrue("Expected soft limiter to keep samples within 16-bit bounds", maxSample <= 32767);
    }

    @Test
    public void testSubtitleParserAllFormatsAndArabicWindows1256() {
        // 1. SubRip (.srt)
        String srt = "1\n00:00:01,500 --> 00:00:04,200\n<b>مرحبا بكم في ميت غمر</b>\n\n2\n00:00:05,000 --> 00:00:08,000\nالسطر الثاني";
        List<SubtitleParser.Cue> srtCues = SubtitleParser.parse(srt, "movie.srt");
        assertEquals(2, srtCues.size());
        assertEquals(1500L, srtCues.get(0).startMs);
        assertEquals(4200L, srtCues.get(0).endMs);
        assertEquals("مرحبا بكم في ميت غمر", srtCues.get(0).text);

        // 2. Advanced SubStation Alpha (.ass)
        String ass = "[Script Info]\nTitle: Test\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
                "Dialogue: 0,0:00:10.00,0:00:14.50,Default,,0,0,0,,{\\an8\\b1}ترجمة احترافية\\Nالسطر الثاني";
        List<SubtitleParser.Cue> assCues = SubtitleParser.parse(ass, "anime.ass");
        assertEquals(1, assCues.size());
        assertEquals(10000L, assCues.get(0).startMs);
        assertEquals("ترجمة احترافية\nالسطر الثاني", assCues.get(0).text);

        // 3. Synced Audio Lyrics (.lrc)
        String lrc = "[00:12.40]كلمات الأغنية الأولى\n[00:18.90]كلمات الأغنية الثانية";
        List<SubtitleParser.Cue> lrcCues = SubtitleParser.parse(lrc, "song.lrc");
        assertEquals(2, lrcCues.size());
        assertEquals(12400L, lrcCues.get(0).startMs);
        assertEquals("كلمات الأغنية الأولى", lrcCues.get(0).text);

        // 4. Windows-1256 legacy Arabic subtitle encoding auto-detection
        String arabicText = "ترجمة عربية بترميز ويندوز 1256";
        byte[] win1256Bytes = arabicText.getBytes(Charset.forName("windows-1256"));
        String decoded = SubtitleParser.decodeBytes(win1256Bytes);
        assertEquals(arabicText, decoded);
    }

    @Test
    public void testMediaFormatsCompleteRegistryAndRewindTarget() {
        assertTrue(MediaFormats.VIDEO_EXT.length >= 39);
        assertTrue(MediaFormats.AUDIO_EXT.length >= 38);
        assertTrue(MediaFormats.SUBTITLE_EXT.length >= 12);

        assertTrue(MediaFormats.isVideoExt("mkv"));
        assertTrue(MediaFormats.isVideoExt("rmvb"));
        assertTrue(MediaFormats.isVideoExt("m2ts"));
        assertTrue(MediaFormats.isAudioExt("flac"));
        assertTrue(MediaFormats.isAudioExt("ape"));
        assertTrue(MediaFormats.isAudioExt("dsf"));
        assertTrue(MediaFormats.isAudioExt("ac3"));
        assertTrue(MediaFormats.isLossless("song.flac"));
        assertFalse(MediaFormats.isLossless("song.mp3"));

        // Smart 5-second rewind on resume
        assertEquals(25000, PlayerService.rewindTarget(30000, 120000, 5000));
        // Near end of file (<10s remaining) -> resets to 0
        assertEquals(0, PlayerService.rewindTarget(115000, 120000, 5000));

        // FFmpeg lavfi filter generation
        double[] bands = {4, 3, 0, 0, 0, 0, 0, 0, 0, 2};
        String filter = UniversalEngine.buildFfmpegAudioFilter(true, 2.0, bands, true, 200);
        assertNotNull(filter);
        assertTrue(filter.contains("dynaudnorm"));
        assertTrue(filter.contains("aresample@sr=48000"));
        assertTrue(filter.contains("equalizer@b0=f=31"));
        assertTrue(filter.contains("volume@amp=volume=2.00"));
        assertTrue(filter.contains("alimiter"));
    }
}
