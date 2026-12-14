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

    @Test
    public void testPhase1VocalRemoverKaraokeAndVoiceFocus() throws Exception {
        DspAudioProcessor dsp = new DspAudioProcessor();
        AudioProcessor.AudioFormat fmt = new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT);
        dsp.configure(fmt);

        // 1. Test Karaoke mode: pure center-panned 1000 Hz vocal (L == R) should be cancelled (>90% reduction)
        dsp.setFuturisticDsp(DspAudioProcessor.VOCAL_KARAOKE, DspAudioProcessor.SPATIAL_OFF, false);
        int frames = 512;
        ByteBuffer centerVocal = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder());
        long inEnergy = 0;
        for (int i = 0; i < frames; i++) {
            short v = (short) (12000.0 * Math.sin(2.0 * Math.PI * 1000.0 * i / 48000.0));
            centerVocal.putShort(v); // L
            centerVocal.putShort(v); // R (identical center vocal)
            inEnergy += (long) v * v * 2;
        }
        centerVocal.flip();
        dsp.queueInput(centerVocal);
        ByteBuffer outKaraoke = dsp.getOutput();
        long outEnergy = 0;
        while (outKaraoke.remaining() >= 2) {
            long s = outKaraoke.getShort();
            outEnergy += s * s;
        }
        assertTrue("Karaoke mode must cancel >85% of 1kHz center vocal energy", outEnergy < inEnergy * 0.15);

        // 2. Test Voice Focus mode: out-of-phase side noise (L == -R) should be heavily attenuated
        dsp.setFuturisticDsp(DspAudioProcessor.VOCAL_VOICE, DspAudioProcessor.SPATIAL_OFF, false);
        ByteBuffer sideNoise = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder());
        long sideInEnergy = 0;
        for (int i = 0; i < frames; i++) {
            short v = (short) (10000.0 * Math.sin(2.0 * Math.PI * 1200.0 * i / 48000.0));
            sideNoise.putShort(v);
            sideNoise.putShort((short) -v);
            sideInEnergy += (long) v * v * 2;
        }
        sideNoise.flip();
        dsp.queueInput(sideNoise);
        ByteBuffer outVoice = dsp.getOutput();
        long sideOutEnergy = 0;
        while (outVoice.remaining() >= 2) {
            long s = outVoice.getShort();
            sideOutEnergy += s * s;
        }
        assertTrue("Voice Focus mode must attenuate out-of-phase side instruments by >90%", sideOutEnergy < sideInEnergy * 0.10);
    }

    @Test
    public void testPhase1Spatial8dAndTempleReverbAndSilenceSkipper() throws Exception {
        DspAudioProcessor dsp = new DspAudioProcessor();
        AudioProcessor.AudioFormat fmt = new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT);
        dsp.configure(fmt);

        // 1. Test Temple Acoustics Reverb: impulse followed by silence must produce echoing reverb tail
        dsp.setFuturisticDsp(DspAudioProcessor.VOCAL_OFF, DspAudioProcessor.SPATIAL_TEMPLE, false);
        int frames = 6000; // 125ms > tap1 (37ms) and tap2 (73ms)
        ByteBuffer impulse = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder());
        for (int i = 0; i < frames; i++) {
            short v = (i < 200) ? (short) 16000 : (short) 0;
            impulse.putShort(v);
            impulse.putShort(v);
        }
        impulse.flip();
        dsp.queueInput(impulse);
        ByteBuffer revOut = dsp.getOutput();
        long tailEnergy = 0;
        for (int i = 0; i < frames; i++) {
            short l = revOut.getShort();
            short r = revOut.getShort();
            if (i > 1700) { // After 35ms, input is 0, so any signal is pure Temple Reverb tail!
                tailEnergy += (long) l * l + (long) r * r;
            }
        }
        assertTrue("Temple Acoustics reverb must generate non-zero echo tail after impulse", tailEnergy > 1_000_000L);

        // 2. Test Smart Silence Skipper detection
        dsp.setFuturisticDsp(DspAudioProcessor.VOCAL_OFF, DspAudioProcessor.SPATIAL_OFF, true);
        int silentFrames = 14000; // ~290ms at 48kHz (> 250ms threshold)
        ByteBuffer silenceBuf = ByteBuffer.allocateDirect(silentFrames * 4).order(ByteOrder.nativeOrder());
        for (int i = 0; i < silentFrames * 2; i++) silenceBuf.putShort((short) 5); // ~ -76 dBFS
        silenceBuf.flip();
        dsp.queueInput(silenceBuf);
        assertTrue("Silence Skipper must detect continuous silence > 250ms", dsp.isCurrentlyInSilence());

        // Feed active speech frame and verify immediate recovery from silence state
        ByteBuffer speechBuf = ByteBuffer.allocateDirect(1024 * 4).order(ByteOrder.nativeOrder());
        for (int i = 0; i < 1024 * 2; i++) speechBuf.putShort((short) 4000); // ~ -18 dBFS
        speechBuf.flip();
        dsp.queueInput(speechBuf);
        assertFalse("Silence Skipper must exit silence state immediately when speech resumes", dsp.isCurrentlyInSilence());
        assertTrue("Visualizer bands must respond to active audio", dsp.getVisualizerBands()[4] > 10);
    }

    @Test
    public void testPhase2VideoStudioAndLiveVisualizer() throws Exception {
        // 1. Validate A-B clip range checks and deterministic output file naming
        assertTrue(VideoStudio.validateClipRange(5000, 18000, 60000));
        assertFalse("Range shorter than 400ms must be rejected", VideoStudio.validateClipRange(5000, 5200, 60000));
        assertFalse("Start past duration must be rejected", VideoStudio.validateClipRange(70000, 80000, 60000));

        String snapName = VideoStudio.buildSnapshotFilename("فيلم فرعوني: الأهرامات", 65000);
        assertTrue(snapName.startsWith("Mit3mr_"));
        assertTrue(snapName.endsWith("_01m05s.jpg"));

        String clipName = VideoStudio.buildClipFilename("أغنية النيل", 10000, 25000, "audio");
        assertTrue(clipName.endsWith("_10s-25s.m4a"));

        // 2. Verify Live 8-Bar Pharaonic Visualizer responds distinctly to Bass (80 Hz) vs Treble (6000 Hz)
        DspAudioProcessor dsp = new DspAudioProcessor();
        AudioProcessor.AudioFormat fmt = new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT);
        dsp.configure(fmt);

        int frames = 1024;
        ByteBuffer bassWave = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder());
        for (int i = 0; i < frames; i++) {
            short s = (short) (14000.0 * Math.sin(2.0 * Math.PI * 80.0 * i / 48000.0));
            bassWave.putShort(s);
            bassWave.putShort(s);
        }
        bassWave.flip();
        dsp.queueInput(bassWave);
        int[] bassBars = dsp.getVisualizerBands();
        assertTrue("Low frequency 80Hz signal must energize bass bar[0] > high bar[7]", bassBars[0] > bassBars[7]);

        ByteBuffer trebleWave = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder());
        for (int i = 0; i < frames; i++) {
            short s = (short) (14000.0 * Math.sin(2.0 * Math.PI * 6000.0 * i / 48000.0));
            trebleWave.putShort(s);
            trebleWave.putShort(s);
        }
        trebleWave.flip();
        dsp.queueInput(trebleWave);
        int[] trebleBars = dsp.getVisualizerBands();
        assertTrue("High frequency 6kHz signal must energize treble bar[6]", trebleBars[6] > 25);
    }

    @Test
    public void testPhase3SmartSensorsFlipToPauseAndPocketGuard() {
        SmartSensorManager sm = new SmartSensorManager(null, null);
        sm.configure(true, true);

        // 1. Phone starts upright / face-up (z = +9.5 m/s^2)
        assertFalse(sm.evaluateAccelerometer(0.2f, 0.5f, 9.5f, 1000L));
        // 2. Phone is tilted in hand (z = -5.0, y = 7.0) -> must NOT false-trigger
        assertFalse(sm.evaluateAccelerometer(0.5f, 7.0f, -5.0f, 1200L));
        // 3. Phone is placed flat face-down on table (z = -9.6, x = 0.1, y = 0.2) at t=2000ms
        assertFalse(sm.evaluateAccelerometer(0.1f, 0.2f, -9.6f, 2000L));
        // 4. Held flat face-down for 350ms (t=2350ms) -> MUST trigger Flip-to-Pause!
        assertTrue("Flip-to-Pause must trigger after 350ms flat face-down", sm.evaluateAccelerometer(0.1f, 0.2f, -9.6f, 2350L));
        // 5. Must not re-trigger while remaining face-down without first picking phone back up
        assertFalse(sm.evaluateAccelerometer(0.1f, 0.2f, -9.6f, 4000L));

        // 6. Pocket Guard proximity evaluation
        assertTrue("Proximity 0.0 cm must activate Pocket Guard", sm.evaluateProximity(0.0f, 5.0f));
        assertFalse("Proximity 5.0 cm must deactivate Pocket Guard", sm.evaluateProximity(5.0f, 5.0f));
    }

    @Test
    public void testPhase4PharaonicSecretVaultPinAndFileLifecycle() throws Exception {
        // 1. Verify salted SHA-256 PIN hashing determinism and security
        String h1 = VaultManager.hashPin("2580");
        String h2 = VaultManager.hashPin("2580");
        String h3 = VaultManager.hashPin("9999");
        assertEquals(64, h1.length());
        assertEquals(h1, h2);
        assertFalse(h1.equals(h3));

        // 2. Verify full file import, verification, listing, and deletion in temporary vault folder
        java.io.File tempVault = java.nio.file.Files.createTempDirectory("pharaoh_vault_test").toFile();
        try {
            byte[] sampleMedia = "FAKE_FLAC_AUDIO_STREAM_PAYLOAD_FOR_VAULT_TEST_1234567890".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            org.json.JSONObject item = VaultManager.importStreamToVault(
                    tempVault,
                    new java.io.ByteArrayInputStream(sampleMedia),
                    "أسرار الأهرامات.flac",
                    "audio");
            assertNotNull(item);
            String id = item.getString("id");
            assertEquals("FLAC", item.getString("badge"));
            assertEquals(sampleMedia.length, item.getLong("size"));

            org.json.JSONArray listed = VaultManager.listItems(tempVault);
            assertEquals(1, listed.length());

            boolean deleted = VaultManager.deleteFromVault(tempVault, id);
            assertTrue(deleted);
            assertEquals(0, VaultManager.listItems(tempVault).length());
        } finally {
            java.io.File[] files = tempVault.listFiles();
            if (files != null) for (java.io.File f : files) f.delete();
            tempVault.delete();
        }
    }

    @Test
    public void testInstantTouchVolumeSubStepInterpolationAndZeroRedundantIpc() {
        int maxSteps = 15;
        assertEquals(0, DspAudioProcessor.computeHardwareVolumeStep(0.0f, maxSteps));
        assertEquals(0.0f, DspAudioProcessor.computeSubStepAudioGain(0.0f, maxSteps), 0.0001f);

        int transitions = 0;
        int prevStep = 0;
        for (int pct = 1; pct <= 100; pct++) {
            float targetVol = pct / 100.0f;
            int step = DspAudioProcessor.computeHardwareVolumeStep(targetVol, maxSteps);
            float subGain = DspAudioProcessor.computeSubStepAudioGain(targetVol, maxSteps);
            assertTrue("Step must be > 0 for audible volume " + pct + "%", step >= 1 && step <= maxSteps);
            assertTrue("Sub-step gain must be in (0, 1]", subGain > 0f && subGain <= 1.0f);

            // Effective output = (step / maxSteps) * subGain must match targetVol with < 0.1% error
            float effectiveVol = (step / (float) maxSteps) * subGain;
            assertEquals("Continuous 1% volume resolution at " + pct + "%", targetVol, effectiveVol, 0.001f);

            if (step != prevStep) {
                transitions++;
                prevStep = step;
            }
        }
        // Hardware Binder IPC transitions across 100% swipe must never exceed maxSteps (15)
        assertEquals("Hardware volume Binder IPC calls must be deduplicated to exactly 15 steps", maxSteps, transitions);
    }

    @Test
    public void testAutoNextFolderQueueAndDspPostEndOfStreamRecovery() throws Exception {
        // 1. Verify end-of-track auto-next transitions across playlist & repeat modes
        assertEquals(1, PlayerService.nextIndexOnComplete(0, 5, "off", false));
        assertEquals(4, PlayerService.nextIndexOnComplete(3, 5, "off", false));
        assertEquals(-1, PlayerService.nextIndexOnComplete(4, 5, "off", false));
        assertEquals(0, PlayerService.nextIndexOnComplete(4, 5, "all", false));
        assertEquals(2, PlayerService.nextIndexOnComplete(2, 5, "one", false));
        assertEquals(2, PlayerService.nextIndexOnComplete(2, 5, "off", true));

        // 2. Verify natural folder sorting (Episode 2 before Episode 10) & same-folder queue building
        assertTrue(PlayerService.compareNatural("Episode 2.mkv", "Episode 10.mkv") < 0);
        java.io.File tempDir = java.nio.file.Files.createTempDirectory("mit3mr_folder_queue_test").toFile();
        try {
            java.io.File v10 = new java.io.File(tempDir, "video10.mp4");
            java.io.File v2 = new java.io.File(tempDir, "video2.mkv");
            java.io.File v1 = new java.io.File(tempDir, "video1.mp4");
            java.io.File txt = new java.io.File(tempDir, "notes.txt");
            v10.createNewFile(); v2.createNewFile(); v1.createNewFile(); txt.createNewFile();

            MainActivity.FolderQueue fq = MainActivity.buildFileFolderQueue(v2, "video");
            assertEquals("Only the 3 video files must be queued", 3, fq.items.size());
            assertEquals("video1", fq.items.get(0).title);
            assertEquals("video2", fq.items.get(1).title);
            assertEquals("video10", fq.items.get(2).title);
            assertEquals("Clicked file video2 must be at startIndex 1", 1, fq.startIndex);
        } finally {
            java.io.File[] files = tempDir.listFiles();
            if (files != null) for (java.io.File f : files) f.delete();
            tempDir.delete();
        }

        // 3. Verify DspAudioProcessor recovers cleanly after queueEndOfStream() for the next track!
        DspAudioProcessor dsp = new DspAudioProcessor();
        AudioProcessor.AudioFormat fmt = new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT);
        dsp.configure(fmt);
        dsp.queueEndOfStream();
        assertTrue("Processor must report ended after queueEndOfStream", dsp.isEnded());

        // Reconfigure (simulating next track start or replaying after finish)
        dsp.configure(fmt);
        assertFalse("Processor MUST NOT stay ended after reconfigure for next track", dsp.isEnded());

        ByteBuffer nextTrackBuf = ByteBuffer.allocateDirect(256 * 4).order(ByteOrder.nativeOrder());
        for (int i = 0; i < 512; i++) nextTrackBuf.putShort((short) 8000);
        nextTrackBuf.flip();
        dsp.queueInput(nextTrackBuf);
        ByteBuffer out = dsp.getOutput();
        assertEquals("Next track PCM audio must flow immediately after previous track ended", 256 * 4, out.remaining());

        // 4. Verify MainActivity recognizes playback commands that require PlayerService auto-revival
        assertTrue(MainActivity.needsPlayerService("play"));
        assertTrue(MainActivity.needsPlayerService("playList"));
        assertTrue(MainActivity.needsPlayerService("toggle"));
        assertTrue(MainActivity.needsPlayerService("shareMedia"));
        assertTrue(MainActivity.needsPlayerService("renameMedia"));
        assertFalse(MainActivity.needsPlayerService("updateApp"));
    }

    @Test
    public void testMediaFileManagerSanitizationLocationDecodingAndLocalRename() throws Exception {
        // 1. Filename sanitization & automatic extension preservation
        assertEquals("فيلم الأهرامات.mp4", MediaFileManager.buildSanitizedFilename("old_clip.mp4", "فيلم الأهرامات"));
        assertEquals("فيلم الأهرامات.mp4", MediaFileManager.buildSanitizedFilename("old_clip.mp4", "فيلم الأهرامات.mp4"));
        assertEquals("clean name.mkv", MediaFileManager.buildSanitizedFilename("raw.mkv", "clean:/\\*?\"<>|name"));
        assertEquals(null, MediaFileManager.buildSanitizedFilename("raw.mkv", "   ...  "));

        // 2. ExternalStorage SAF document ID path decoding
        assertEquals("/storage/emulated/0/Movies/Clips/demo.mp4",
                MediaFileManager.decodeExternalStorageDocumentId("primary:Movies/Clips/demo.mp4"));
        assertEquals("/storage/9C33-6BBD/Videos/trip.mkv",
                MediaFileManager.decodeExternalStorageDocumentId("9C33-6BBD:Videos/trip.mkv"));

        // 3. Real local file rename on disk with overwrite protection & content verification
        java.io.File tempDir = java.nio.file.Files.createTempDirectory("mit3mr_rename_test").toFile();
        try {
            java.io.File orig = new java.io.File(tempDir, "clip_01.mp4");
            java.nio.file.Files.write(orig.toPath(), "SAMPLE_MP4_BYTES_12345".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            java.io.File existing = new java.io.File(tempDir, "taken.mp4");
            java.nio.file.Files.write(existing.toPath(), "OTHER".getBytes(java.nio.charset.StandardCharsets.UTF_8));

            // Must refuse overwriting an existing file
            boolean threwOnCollision = false;
            try {
                MediaFileManager.renameLocalFile(orig, "taken");
            } catch (IllegalStateException expected) {
                threwOnCollision = true;
            }
            assertTrue("Rename must refuse overwriting an existing file", threwOnCollision);
            assertTrue("Original file must stay intact after rejected rename", orig.exists());

            // Must rename cleanly while preserving .mp4 extension and exact bytes
            java.io.File renamed = MediaFileManager.renameLocalFile(orig, "فيديو ميت غمر الجديد");
            assertEquals("فيديو ميت غمر الجديد.mp4", renamed.getName());
            assertTrue(renamed.exists());
            assertFalse(orig.exists());
            assertEquals("SAMPLE_MP4_BYTES_12345",
                    new String(java.nio.file.Files.readAllBytes(renamed.toPath()), java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            java.io.File[] files = tempDir.listFiles();
            if (files != null) for (java.io.File f : files) f.delete();
            tempDir.delete();
        }
    }

    @Test
    public void testM3uLiveIptvParserAndPersistence() throws Exception {
        String sampleM3u = "#EXTM3U\n"
                + "#EXTINF:-1 tvg-id=\"ch1\" tvg-name=\"Nile Sports\" tvg-logo=\"https://example.com/logo.png\" group-title=\"Sports\",قناة النيل الرياضية HD\n"
                + "#EXTVLCOPT:http-user-agent=CustomIPTV/2.0\n"
                + "#EXTVLCOPT:http-referrer=https://example.com/\n"
                + "https://stream.example.com/live/sports1.m3u8\n"
                + "#EXTINF:-1 group-title=\"News\",Al Qahera News\n"
                + "http://stream.example.com:8080/live/news.ts|User-Agent=PipeUA&Referer=http://ref.test/\n"
                + "#EXTGRP:Movies\n"
                + "#EXTINF:-1,Classic Cinema\n"
                + "https://stream.example.com/cinema/master.m3u8\n";

        List<M3uParser.Channel> channels = M3uParser.parse(sampleM3u);
        assertEquals(3, channels.size());

        assertEquals("قناة النيل الرياضية HD", channels.get(0).name);
        assertEquals("Sports", channels.get(0).group);
        assertEquals("CustomIPTV/2.0", channels.get(0).userAgent);
        assertEquals("https://example.com/", channels.get(0).referrer);
        assertTrue(channels.get(0).isLive);

        assertEquals("Al Qahera News", channels.get(1).name);
        assertEquals("News", channels.get(1).group);
        assertEquals("http://stream.example.com:8080/live/news.ts", channels.get(1).url);
        assertEquals("PipeUA", channels.get(1).userAgent);
        assertEquals("http://ref.test/", channels.get(1).referrer);

        assertEquals("Movies", channels.get(2).group);

        // Verify persistence save & reload round-trip on disk
        java.io.File tmp = java.io.File.createTempFile("mit3mr_iptv_", ".json");
        try {
            M3uParser.saveChannels(tmp, channels);
            assertTrue(tmp.exists() && tmp.length() > 0);
            org.json.JSONArray loaded = M3uParser.loadSavedChannels(tmp);
            assertEquals(3, loaded.length());
            assertEquals("قناة النيل الرياضية HD", loaded.getJSONObject(0).getString("title"));
            assertTrue(loaded.getJSONObject(0).getBoolean("live"));
        } finally {
            tmp.delete();
        }
    }
}
