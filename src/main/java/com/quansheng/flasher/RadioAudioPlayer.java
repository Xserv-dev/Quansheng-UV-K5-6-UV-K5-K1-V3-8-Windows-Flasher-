package com.quansheng.flasher;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class RadioAudioPlayer {
    private static final int OUTPUT_RATE = 48_000;
    private static final int QUEUE_CAPACITY = 32;

    private final ArrayBlockingQueue<byte[]> audioQueue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final Consumer<String> errorHandler;
    private volatile boolean playing;
    private SourceDataLine line;
    private Thread outputThread;

    RadioAudioPlayer(Consumer<String> errorHandler) {
        this.errorHandler = errorHandler;
    }

    synchronized void start() throws LineUnavailableException {
        if (playing) {
            return;
        }
        AudioFormat format = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED,
                OUTPUT_RATE, 16, 1, 2, OUTPUT_RATE, false);
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
        SourceDataLine output = (SourceDataLine) AudioSystem.getLine(info);
        output.open(format, 8192);
        output.start();
        audioQueue.clear();
        line = output;
        playing = true;
        outputThread = new Thread(() -> writeAudio(output), "radio-audio-output");
        outputThread.setDaemon(true);
        outputThread.start();
    }

    void accept(ScreenMirrorProtocol.AudioFrame frame) {
        if (!playing) {
            return;
        }
        byte[] pcm = toOutputPcm(frame.samples(), frame.sampleRate());
        if (!audioQueue.offer(pcm)) {
            audioQueue.poll();
            audioQueue.offer(pcm);
        }
    }

    synchronized void stop() {
        playing = false;
        audioQueue.clear();
        Thread previousThread = outputThread;
        outputThread = null;
        SourceDataLine previousLine = line;
        line = null;
        if (previousThread != null) {
            previousThread.interrupt();
        }
        if (previousLine != null) {
            previousLine.stop();
            previousLine.flush();
            previousLine.close();
        }
    }

    private void writeAudio(SourceDataLine output) {
        try {
            while (playing && !Thread.currentThread().isInterrupted()) {
                byte[] pcm = audioQueue.poll(100, TimeUnit.MILLISECONDS);
                if (pcm == null) {
                    continue;
                }
                int offset = 0;
                while (playing && offset < pcm.length) {
                    int written = output.write(pcm, offset, pcm.length - offset);
                    if (written <= 0) {
                        break;
                    }
                    offset += written;
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IllegalStateException failure) {
            if (playing) {
                playing = false;
                audioQueue.clear();
                errorHandler.accept("PC audio output stopped: " + failure.getMessage());
            }
        }
    }

    private static byte[] toOutputPcm(short[] input, int inputRate) {
        int outputSamples = Math.max(1,
                (int) Math.round(input.length * (double) OUTPUT_RATE / inputRate));
        byte[] pcm = new byte[outputSamples * 2];
        for (int i = 0; i < outputSamples; i++) {
            double sourcePosition = i * (double) inputRate / OUTPUT_RATE;
            int left = Math.min((int) sourcePosition, input.length - 1);
            int right = Math.min(left + 1, input.length - 1);
            double fraction = sourcePosition - left;
            int sample = (int) Math.round(input[left] + (input[right] - input[left]) * fraction);
            int scaled = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, sample << 4));
            pcm[i * 2] = (byte) scaled;
            pcm[i * 2 + 1] = (byte) (scaled >>> 8);
        }
        return pcm;
    }
}
