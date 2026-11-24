package com.ravnex.clip;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Streams bounded, timestamped windows of mono 16-kHz PCM to speech recognition. */
final class PcmAudio {
    static final int RATE = 16000;
    private static final int WINDOW = 26 * RATE;
    private static final int OVERLAP = 2 * RATE;
    private static final long DECODER_STALL_MS = 45_000;

    interface Window { void accept(long startUs, float[] samples) throws Exception; }

    static void read(Context context, Uri uri, AtomicBoolean cancelled, Window receiver) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        boolean started = false;
        try {
            extractor.setDataSource(context, uri, null);
            MediaFormat input = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat candidate = extractor.getTrackFormat(i);
                String mime = candidate.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    extractor.selectTrack(i);
                    input = candidate;
                    break;
                }
            }
            if (input == null) throw new IOException("Kaynakta ses izi yok.");
            decoder = MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME));
            decoder.configure(input, null, null, 0);
            decoder.start();
            started = true;
            PcmAudio audio = new PcmAudio(receiver);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            MediaFormat decodedFormat = null;
            boolean feeding = true;
            long lastProgressMs = SystemClock.elapsedRealtime();
            while (!cancelled.get()) {
                if (feeding) {
                    int index = decoder.dequeueInputBuffer(0);
                    if (index >= 0) {
                        ByteBuffer buffer = decoder.getInputBuffer(index);
                        buffer.clear();
                        int length = extractor.readSampleData(buffer, 0);
                        if (length < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            feeding = false;
                        } else {
                            decoder.queueInputBuffer(index, 0, length, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                        lastProgressMs = SystemClock.elapsedRealtime();
                    }
                }
                int index = decoder.dequeueOutputBuffer(info, 10_000);
                if (index >= 0) {
                    try {
                        if (info.size > 0) {
                            ByteBuffer bytes = decoder.getOutputBuffer(index).order(ByteOrder.nativeOrder());
                            bytes.position(info.offset);
                            bytes.limit(info.offset + info.size);
                            if (decodedFormat == null) decodedFormat = decoder.getOutputFormat(index);
                            audio.consume(bytes, decodedFormat, info.presentationTimeUs);
                        }
                    } finally {
                        decoder.releaseOutputBuffer(index, false);
                    }
                    lastProgressMs = SystemClock.elapsedRealtime();
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        audio.finish();
                        return;
                    }
                } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    decodedFormat = decoder.getOutputFormat();
                    lastProgressMs = SystemClock.elapsedRealtime();
                } else if (SystemClock.elapsedRealtime() - lastProgressMs >= DECODER_STALL_MS) {
                    throw new IOException("Ses kod çözücüsü zaman aşımına uğradı.");
                }
            }
            throw new CancellationException();
        } finally {
            try {
                if (decoder != null) {
                    try { if (started) decoder.stop(); } finally { decoder.release(); }
                }
            } finally {
                extractor.release();
            }
        }
    }

    private final Window receiver;
    private final float[] samples = new float[WINDOW];
    private int size, newSamples;
    private long startUs = -1;
    private long nextSampleUs = -1;
    private long clockStartUs;
    private long sampleIndex;
    private long previousUs;
    private float previous;
    private float sum;
    private int count;

    private PcmAudio(Window receiver) { this.receiver = receiver; }

    private void consume(ByteBuffer bytes, MediaFormat format, long pts) throws Exception {
        int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        int sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int encoding = format.containsKey(MediaFormat.KEY_PCM_ENCODING)
                ? format.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
        if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) {
            throw new IOException("PCM ses biçimi desteklenmiyor: " + encoding);
        }
        if (startUs < 0 || Math.abs(pts - previousUs) > 250_000) {
            finish();
            startUs = Math.max(0, pts);
            clockStartUs = pts;
            nextSampleUs = pts;
            sampleIndex = 0;
            sum = 0;
            count = 0;
        }
        int frames = bytes.remaining() / ((encoding == AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2) * channels);
        double sourceSampleUs = 1_000_000d / sourceRate;
        for (int frame = 0; frame < frames; frame++) {
            float value = 0;
            for (int channel = 0; channel < channels; channel++) {
                value += encoding == AudioFormat.ENCODING_PCM_FLOAT ? bytes.getFloat() : bytes.getShort() / 32768f;
            }
            value /= channels;
            long timeUs = pts + Math.round(frame * sourceSampleUs);
            sum += value;
            count++;
            while (nextSampleUs <= timeUs) {
                float sample = count > 1 ? sum / count : value;
                if (sourceRate < RATE && timeUs > previousUs && nextSampleUs >= previousUs) {
                    sample = previous + (value - previous) * (nextSampleUs - previousUs) / (timeUs - previousUs);
                }
                append(sample);
                nextSampleUs = clockStartUs + (++sampleIndex * 1_000_000 + RATE / 2) / RATE;
                sum = 0;
                count = 0;
            }
            previous = value;
            previousUs = timeUs;
        }
    }

    private void append(float value) throws Exception {
        samples[size++] = value;
        newSamples++;
        if (size == WINDOW) {
            receiver.accept(startUs, samples);
            System.arraycopy(samples, WINDOW - OVERLAP, samples, 0, OVERLAP);
            startUs += (WINDOW - OVERLAP) * 1_000_000L / RATE;
            size = OVERLAP;
            newSamples = 0;
        }
    }

    private void finish() throws Exception {
        if (newSamples > 0) receiver.accept(startUs, Arrays.copyOf(samples, size));
        size = 0;
        newSamples = 0;
    }
}
