package com.quansheng.flasher;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class DfuProtocol {
    public static final int DEVICE_INFO = 0x0518;
    public static final int FIRMWARE_PAGE = 0x0519;
    public static final int PAGE_RESPONSE = 0x051A;
    public static final int VERSION_HANDSHAKE = 0x0530;

    private static final byte[] XOR_KEY = {
            0x16, 0x6C, 0x14, (byte) 0xE6, 0x2E, (byte) 0x91, 0x0D, 0x40,
            0x21, 0x35, (byte) 0xD5, 0x40, 0x13, 0x03, (byte) 0xE9, (byte) 0x80
    };

    private DfuProtocol() {
    }

    public enum Target {
        K5_LEGACY,
        K5_V3,
        K1
    }

    public record Message(int type, byte[] data) {
    }

    public static Target targetForBootloader(String version) {
        return switch (version.trim()) {
            case "2.00.06", "2.00.064", "5.00.01" -> Target.K5_LEGACY;
            case "7.00.07" -> Target.K5_V3;
            case "7.02.02", "7.03.01", "7.03.02", "7.03.03" -> Target.K1;
            default -> null;
        };
    }

    public static String modelName(String version) {
        return switch (version.trim()) {
            case "2.00.06", "2.00.064" -> "UV-K5 V1";
            case "5.00.01" -> "UV-K5 V2";
            case "7.00.07" -> "UV-K5 V3 / UV-K1(8) V3";
            case "7.02.02", "7.03.01", "7.03.02", "7.03.03" -> "UV-K1";
            default -> "Unknown bootloader";
        };
    }

    public static boolean selectionMatches(String version, String selection) {
        if ("Auto-detect".equals(selection)) {
            return targetForBootloader(version) != null;
        }
        Target target = targetForBootloader(version);
        Target selectedTarget = targetForModelSelection(selection);
        return target != null && target == selectedTarget;
    }

    public static Target targetForModelSelection(String selection) {
        return switch (selection) {
            case "UV-K5 V1/V2 (legacy)" -> Target.K5_LEGACY;
            case "UV-K5 V3 / UV-K1(8) V3" -> Target.K5_V3;
            case "UV-K1 (standard)" -> Target.K1;
            default -> null;
        };
    }

    public static byte[] buildPacket(int messageType, byte[] data) {
        if (messageType < 0 || messageType > 0xffff) {
            throw new IllegalArgumentException("Invalid DFU message size or type.");
        }

        ByteArrayOutputStream inner = new ByteArrayOutputStream(4 + data.length + 1);
        writeU16(inner, messageType);
        writeU16(inner, data.length);
        inner.writeBytes(data);
        if ((inner.size() & 1) != 0) {
            inner.write(0);
        }
        if (inner.size() > 0xffff) {
            throw new IllegalArgumentException("Invalid DFU message size or type.");
        }

        byte[] plain = inner.toByteArray();
        byte[] obfuscated = Arrays.copyOf(plain, plain.length + 2);
        int crc = crc16(plain, 0, plain.length);
        obfuscated[plain.length] = (byte) crc;
        obfuscated[plain.length + 1] = (byte) (crc >>> 8);
        for (int i = 0; i < obfuscated.length; i++) {
            obfuscated[i] ^= XOR_KEY[i % XOR_KEY.length];
        }

        ByteArrayOutputStream packet = new ByteArrayOutputStream(obfuscated.length + 8);
        packet.write(0xab);
        packet.write(0xcd);
        writeU16(packet, plain.length);
        packet.writeBytes(obfuscated);
        packet.write(0xdc);
        packet.write(0xba);
        return packet.toByteArray();
    }

    public static Message parsePacket(byte[] packet, boolean verifyCrc) {
        if (packet.length < 8 || Byte.toUnsignedInt(packet[0]) != 0xab ||
                Byte.toUnsignedInt(packet[1]) != 0xcd) {
            throw new IllegalArgumentException("Invalid DFU packet header.");
        }
        if (Byte.toUnsignedInt(packet[packet.length - 2]) != 0xdc ||
                Byte.toUnsignedInt(packet[packet.length - 1]) != 0xba) {
            throw new IllegalArgumentException("Invalid DFU packet trailer.");
        }

        int innerLength = readU16(packet, 2);
        if (packet.length != 8 + innerLength || innerLength < 4 || (innerLength & 1) != 0) {
            throw new IllegalArgumentException("Invalid DFU packet length.");
        }

        byte[] plain = Arrays.copyOfRange(packet, 4, 4 + innerLength + 2);
        for (int i = 0; i < plain.length; i++) {
            plain[i] ^= XOR_KEY[i % XOR_KEY.length];
        }
        if (verifyCrc && readU16(plain, innerLength) != crc16(plain, 0, innerLength)) {
            throw new IllegalArgumentException("Invalid DFU packet CRC.");
        }

        int dataLength = readU16(plain, 2);
        if (dataLength > innerLength - 4) {
            throw new IllegalArgumentException("DFU packet data length exceeds its payload.");
        }
        return new Message(readU16(plain, 0), Arrays.copyOfRange(plain, 4, 4 + dataLength));
    }

    public static int crc16(byte[] bytes, int offset, int length) {
        int crc = 0;
        for (int i = offset; i < offset + length; i++) {
            crc ^= Byte.toUnsignedInt(bytes[i]) << 8;
            for (int bit = 0; bit < 8; bit++) {
                if ((crc & 0x8000) != 0) {
                    crc = ((crc << 1) ^ 0x1021) & 0xffff;
                } else {
                    crc = (crc << 1) & 0xffff;
                }
            }
        }
        return crc;
    }

    private static int readU16(byte[] bytes, int offset) {
        return Byte.toUnsignedInt(bytes[offset]) | Byte.toUnsignedInt(bytes[offset + 1]) << 8;
    }

    private static void writeU16(ByteArrayOutputStream stream, int value) {
        stream.write(value & 0xff);
        stream.write((value >>> 8) & 0xff);
    }

    public static final class StreamDecoder {
        private byte[] buffer = new byte[0];

        public List<Message> accept(byte[] bytes, int length) {
            if (length <= 0) {
                return List.of();
            }
            byte[] joined = Arrays.copyOf(buffer, buffer.length + length);
            System.arraycopy(bytes, 0, joined, buffer.length, length);
            buffer = joined;

            List<Message> messages = new ArrayList<>();
            while (buffer.length > 0) {
                int head = findHeader(buffer);
                if (head < 0) {
                    buffer = buffer[buffer.length - 1] == (byte) 0xab
                            ? new byte[]{(byte) 0xab} : new byte[0];
                    break;
                }
                if (head > 0) {
                    buffer = Arrays.copyOfRange(buffer, head, buffer.length);
                }
                if (buffer.length < 4) {
                    break;
                }
                int innerLength = readU16(buffer, 2);
                if (innerLength < 4 || innerLength > 4096) {
                    buffer = Arrays.copyOfRange(buffer, 1, buffer.length);
                    continue;
                }
                int packetLength = innerLength + 8;
                if (buffer.length < packetLength) {
                    break;
                }
                if (Byte.toUnsignedInt(buffer[packetLength - 2]) != 0xdc ||
                        Byte.toUnsignedInt(buffer[packetLength - 1]) != 0xba) {
                    buffer = Arrays.copyOfRange(buffer, 1, buffer.length);
                    continue;
                }
                byte[] packet = Arrays.copyOf(buffer, packetLength);
                try {
                    messages.add(parsePacket(packet, false));
                    buffer = Arrays.copyOfRange(buffer, packetLength, buffer.length);
                } catch (IllegalArgumentException malformedFrame) {
                    buffer = Arrays.copyOfRange(buffer, 1, buffer.length);
                }
            }
            return messages;
        }

        private static int findHeader(byte[] bytes) {
            for (int i = 0; i + 1 < bytes.length; i++) {
                if (Byte.toUnsignedInt(bytes[i]) == 0xab && Byte.toUnsignedInt(bytes[i + 1]) == 0xcd) {
                    return i;
                }
            }
            return -1;
        }
    }
}
