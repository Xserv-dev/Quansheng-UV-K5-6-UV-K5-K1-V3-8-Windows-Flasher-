package com.quansheng.flasher;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

final class ScreenMirrorProtocol {
    static final int WIDTH = 128;
    static final int HEIGHT = 64;
    private static final int FRAMEBUFFER_SIZE = WIDTH * HEIGHT / 8;
    private static final int MAX_PAYLOAD_SIZE = 4096;
    private static final int SCREENSHOT = 0x01;
    private static final int DIFF = 0x02;
    private static final int PAGE_SCREENSHOT = 0x03;
    private static final int PAGE_DIFF = 0x04;
    private static final int FRAME_END = 0x0A;
    private static final int AUDIO_MAX_SAMPLES = 36;

    private byte[] buffer = new byte[0];
    private final byte[] framebuffer = new byte[FRAMEBUFFER_SIZE];
    private final byte[] pageFramebuffer = new byte[FRAMEBUFFER_SIZE];
    private final Consumer<AudioFrame> audioConsumer;

    record AudioFrame(int sampleRate, short[] samples) {
    }

    ScreenMirrorProtocol() {
        this(audioFrame -> { });
    }

    ScreenMirrorProtocol(Consumer<AudioFrame> audioConsumer) {
        this.audioConsumer = audioConsumer;
    }

    List<byte[]> accept(byte[] bytes, int length) {
        if (length < 0 || length > bytes.length) {
            throw new IllegalArgumentException("Invalid screen frame input length.");
        }
        if (length == 0) {
            return List.of();
        }

        byte[] joined = Arrays.copyOf(buffer, buffer.length + length);
        System.arraycopy(bytes, 0, joined, buffer.length, length);
        buffer = joined;

        List<byte[]> frames = new ArrayList<>();
        while (buffer.length > 0) {
            int header = findHeader(buffer);
            if (header < 0) {
                int last = Byte.toUnsignedInt(buffer[buffer.length - 1]);
                buffer = last == 0xaa || last == 0xab || last == 0xa5
                        ? new byte[]{buffer[buffer.length - 1]} : new byte[0];
                break;
            }
            if (header > 0) {
                buffer = Arrays.copyOfRange(buffer, header, buffer.length);
            }
            if (Byte.toUnsignedInt(buffer[0]) == 0xa5) {
                if (!readAudioFrame()) {
                    break;
                }
                continue;
            }
            if (buffer.length < 5) {
                break;
            }

            if (Byte.toUnsignedInt(buffer[0]) == 0xab) {
                if (!skipCommandFrame()) {
                    break;
                }
                continue;
            }

            int type = Byte.toUnsignedInt(buffer[2]);
            int payloadLength = Byte.toUnsignedInt(buffer[3]) << 8 |
                    Byte.toUnsignedInt(buffer[4]);
            if (payloadLength > MAX_PAYLOAD_SIZE) {
                discardHeaderByte();
                continue;
            }
            int packetLength = 6 + payloadLength;
            if (buffer.length < packetLength) {
                break;
            }
            if (Byte.toUnsignedInt(buffer[packetLength - 1]) != FRAME_END) {
                discardHeaderByte();
                continue;
            }

            int payloadOffset = 5;
            if (type == SCREENSHOT && payloadLength == FRAMEBUFFER_SIZE) {
                System.arraycopy(buffer, payloadOffset, framebuffer, 0, FRAMEBUFFER_SIZE);
                frames.add(framebuffer.clone());
            } else if (type == PAGE_SCREENSHOT && payloadLength == FRAMEBUFFER_SIZE) {
                applyPageScreenshot(payloadOffset);
                frames.add(framebuffer.clone());
            } else if (type == DIFF && payloadLength % 9 == 0 && applyDiff(payloadOffset, payloadLength)) {
                frames.add(framebuffer.clone());
            } else if (type == PAGE_DIFF && payloadLength % 9 == 0 &&
                    applyPageDiff(payloadOffset, payloadLength)) {
                convertPageFramebuffer();
                frames.add(framebuffer.clone());
            }
            buffer = Arrays.copyOfRange(buffer, packetLength, buffer.length);
        }
        return frames;
    }

    private boolean readAudioFrame() {
        if (buffer.length < 7) {
            return false;
        }
        int config = Byte.toUnsignedInt(buffer[2]);
        int sampleCount = Byte.toUnsignedInt(buffer[3]);
        if ((config & 0x80) != 0 || (config & 0x03) == 0x03 ||
                (config & 0x04) == 0 || sampleCount < 2 ||
                sampleCount > AUDIO_MAX_SAMPLES || (sampleCount & 1) != 0) {
            discardHeaderByte();
            return true;
        }

        int packetLength = 8 + (sampleCount / 2) * 3;
        if (buffer.length < packetLength) {
            return false;
        }
        int checksum = 0;
        for (int i = 2; i < packetLength - 1; i++) {
            checksum = (checksum + Byte.toUnsignedInt(buffer[i])) & 0xff;
        }
        if (checksum != Byte.toUnsignedInt(buffer[packetLength - 1])) {
            discardHeaderByte();
            return true;
        }

        short[] samples = new short[sampleCount];
        for (int i = 0, offset = 7; i < sampleCount; i += 2, offset += 3) {
            int first = Byte.toUnsignedInt(buffer[offset]) |
                    ((Byte.toUnsignedInt(buffer[offset + 1]) & 0x0f) << 8);
            int second = (Byte.toUnsignedInt(buffer[offset + 1]) >>> 4) |
                    (Byte.toUnsignedInt(buffer[offset + 2]) << 4);
            samples[i] = (short) (first - 2048);
            samples[i + 1] = (short) (second - 2048);
        }
        audioConsumer.accept(new AudioFrame(9600 << (config & 0x03), samples));
        buffer = Arrays.copyOfRange(buffer, packetLength, buffer.length);
        return true;
    }

    private boolean skipCommandFrame() {
        int payloadLength = Byte.toUnsignedInt(buffer[3]);
        if (payloadLength > MAX_PAYLOAD_SIZE) {
            discardHeaderByte();
            return true;
        }
        int packetLength = 5 + payloadLength;
        if (buffer.length < packetLength) {
            return false;
        }
        int checksum = 0;
        for (int i = 2; i < packetLength - 1; i++) {
            checksum = (checksum + Byte.toUnsignedInt(buffer[i])) & 0xff;
        }
        if (checksum != Byte.toUnsignedInt(buffer[packetLength - 1])) {
            discardHeaderByte();
            return true;
        }
        buffer = Arrays.copyOfRange(buffer, packetLength, buffer.length);
        return true;
    }

    private void applyPageScreenshot(int offset) {
        System.arraycopy(buffer, offset, pageFramebuffer, 0, FRAMEBUFFER_SIZE);
        convertPageFramebuffer();
    }

    private void convertPageFramebuffer() {
        for (int page = 0; page < HEIGHT / 8; page++) {
            int pageOffset = page * WIDTH;
            for (int row = 0; row < 8; row++) {
                int rowOffset = (page * 8 + row) * (WIDTH / 8);
                for (int column = 0; column < WIDTH; column += 8) {
                    int packed = 0;
                    for (int bit = 0; bit < 8; bit++) {
                        int pixels = Byte.toUnsignedInt(pageFramebuffer[pageOffset + column + bit]);
                        packed |= ((pixels >>> row) & 1) << bit;
                    }
                    framebuffer[rowOffset + column / 8] = (byte) packed;
                }
            }
        }
    }

    private boolean applyDiff(int offset, int length) {
        for (int i = 0; i < length; i += 9) {
            if (Byte.toUnsignedInt(buffer[offset + i]) >= FRAMEBUFFER_SIZE / 8) {
                return false;
            }
        }
        for (int i = 0; i < length; i += 9) {
            int block = Byte.toUnsignedInt(buffer[offset + i]);
            System.arraycopy(buffer, offset + i + 1, framebuffer, block * 8, 8);
        }
        return true;
    }

    private boolean applyPageDiff(int offset, int length) {
        for (int i = 0; i < length; i += 9) {
            if (Byte.toUnsignedInt(buffer[offset + i]) >= FRAMEBUFFER_SIZE / 8) {
                return false;
            }
        }
        for (int i = 0; i < length; i += 9) {
            int block = Byte.toUnsignedInt(buffer[offset + i]);
            System.arraycopy(buffer, offset + i + 1, pageFramebuffer, block * 8, 8);
        }
        return true;
    }

    private void discardHeaderByte() {
        buffer = Arrays.copyOfRange(buffer, 1, buffer.length);
    }

    private static int findHeader(byte[] bytes) {
        for (int i = 0; i + 1 < bytes.length; i++) {
            int first = Byte.toUnsignedInt(bytes[i]);
            int second = Byte.toUnsignedInt(bytes[i + 1]);
            if ((first == 0xaa && second == 0x55) ||
                    (first == 0xa5 && second == 0x5a) ||
                    (first == 0xab && second == 0xcd)) {
                return i;
            }
        }
        return -1;
    }
}
