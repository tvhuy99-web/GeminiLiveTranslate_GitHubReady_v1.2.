package com.oai.geminilivetranslate.audio;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.List;

/** Mix on the output clock after playback speed conversion. Only one speech clip is resident. */
public final class DubMixer {
    public static final class Clip {
        final long startUs, duckUs;
        final File file;
        public Clip(long startUs, long duckUs, File file) {
            this.startUs = startUs;
            this.duckUs = duckUs;
            this.file = file;
        }
    }

    private final List<Clip> clips;
    private final float original, ducked, voice;
    private final boolean queue;
    private final int rate;
    private int next;
    private long frame, start, duckUntil;
    private short[] samples;
    private int speechRate;

    public DubMixer(List<Clip> clips, float original, float ducked, float voice, boolean queue, int rate) {
        this.clips = clips;
        this.original = original;
        this.ducked = ducked;
        this.voice = voice;
        this.queue = queue;
        this.rate = rate;
    }

    public void mix(ByteBuffer input, ByteBuffer output, int channels) throws IOException {
        while (input.remaining() >= channels * 2) {
            long nowUs = frame * 1_000_000L / rate;
            if (samples != null && (frame - start) * speechRate >= (long) samples.length * rate) {
                samples = null;
            }
            while (next < clips.size() && clips.get(next).startUs <= nowUs && (!queue || samples == null)) {
                Clip clip = clips.get(next++);
                load(clip.file);
                start = frame;
                duckUntil = nowUs + clip.duckUs;
            }
            float speech = 0;
            if (samples != null) {
                double position = (frame - start) * (double) speechRate / rate;
                int i = (int) position;
                int j = Math.min(i + 1, samples.length - 1);
                speech = (float) (samples[i] + (samples[j] - samples[i]) * (position - i)) * voice;
            }
            float gain = nowUs < duckUntil ? ducked : original;
            for (int c = 0; c < channels; c++) {
                int value = Math.round(input.getShort() * gain + speech);
                output.putShort((short) Math.max(-32768, Math.min(32767, value)));
            }
            frame++;
        }
    }

    private void load(File file) throws IOException {
        if (file.length() > 32 * 1024 * 1024) throw new IOException("Đoạn đọc quá dài");
        ByteBuffer wav = ByteBuffer.wrap(Files.readAllBytes(file.toPath())).order(ByteOrder.LITTLE_ENDIAN);
        if (wav.remaining() < 12 || wav.getInt() != 0x46464952 || wav.getInt(8) != 0x45564157)
            throw new IOException("Bộ đọc không trả về WAV");
        wav.position(12);
        int channels = 0;
        while (wav.remaining() >= 8) {
            int tag = wav.getInt();
            int size = wav.getInt();
            if (size < 0 || size > wav.remaining()) break;
            int offset = wav.position();
            if (tag == 0x20746d66 && size >= 16) {
                if (wav.getShort() != 1 || wav.getShort(offset + 14) != 16) break;
                channels = wav.getShort();
                speechRate = wav.getInt();
                if (channels < 1 || channels > 2 || speechRate <= 0) break;
            } else if (tag == 0x61746164 && channels > 0 && size >= channels * 2) {
                samples = new short[size / (2 * channels)];
                for (int i = 0; i < samples.length; i++) {
                    int sample = wav.getShort();
                    if (channels == 2) sample = (sample + wav.getShort()) / 2;
                    samples[i] = (short) sample;
                }
                return;
            }
            if (size == wav.remaining()) break;
            wav.position(offset + size + (size & 1));
        }
        throw new IOException("Cần bộ đọc hỗ trợ WAV PCM 16 bit");
    }
}
