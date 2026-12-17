package com.oai.geminilivetranslate.audio;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

public class DubMixerTest {
    private static ByteBuffer buffer(int bytes) {
        return ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static File speech(int rate, int... pcm) throws IOException {
        int bytes = pcm.length * 2;
        ByteBuffer wav = buffer(44 + bytes);
        wav.putInt(0x46464952).putInt(bytes + 36).putInt(0x45564157).putInt(0x20746d66)
            .putInt(16).putShort((short) 1).putShort((short) 1).putInt(rate).putInt(rate * 2)
            .putShort((short) 2).putShort((short) 16).putInt(0x61746164).putInt(bytes);
        for (int sample : pcm) wav.putShort((short) sample);
        File file = File.createTempFile("speech", ".wav");
        file.deleteOnExit();
        Files.write(file.toPath(), wav.array());
        return file;
    }

    private static void verify(DubMixer mixer, int channels, int... expected) throws IOException {
        ByteBuffer original = buffer(expected.length * 2);
        for (int ignored : expected) original.putShort((short) 1000);
        original.flip();
        ByteBuffer result = buffer(expected.length * 2);
        mixer.mix(original, result, channels);
        result.flip();
        for (int sample : expected) {
            int actual = result.getShort();
            if (actual != sample) throw new AssertionError(actual + " != " + sample);
        }
    }

    @Test public void timingVolumeResamplingAndRecoveryAcrossBuffers() throws IOException {
        DubMixer.Clip clip = new DubMixer.Clip(1000, 4000, speech(500, 200, 400));
        DubMixer mixer = new DubMixer(Collections.singletonList(clip), .5f, .1f, .5f, false, 1000);
        verify(mixer, 2, 500, 500, 200, 200, 250, 250);
        verify(mixer, 2, 300, 300, 300, 300, 500, 500);
    }

    @Test public void queueOrInterruptAndClamp() throws IOException {
        DubMixer.Clip first = new DubMixer.Clip(0, 0, speech(1000, 32767, 300));
        DubMixer.Clip second = new DubMixer.Clip(1000, 0, speech(1000, -100));
        verify(new DubMixer(Arrays.asList(first, second), 1, 1, 1, true, 1000), 1, 32767, 1300, 900);
        verify(new DubMixer(Arrays.asList(first, second), 1, 1, 1, false, 1000), 1, 32767, 900, 1000);
    }

    @Test public void rejectEmptySpeech() throws IOException {
        DubMixer.Clip clip = new DubMixer.Clip(0, 0, speech(1000));
        try {
            verify(new DubMixer(Collections.singletonList(clip), 1, 1, 1, false, 1000), 1, 1000);
            throw new AssertionError("Expected an invalid WAV error");
        } catch (IOException expected) {
            // Never silently produce a video with missing narration.
        }
    }
}
