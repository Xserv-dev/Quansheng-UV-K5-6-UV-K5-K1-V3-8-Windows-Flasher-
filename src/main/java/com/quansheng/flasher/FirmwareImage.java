package com.quansheng.flasher;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class FirmwareImage {
    private static final int MIN_FILE_SIZE = 0x4000;
    private static final int MAX_FILE_SIZE = 2 * 1024 * 1024;
    private static final int VERSION_OFFSET = 0x2000;
    private static final int VERSION_LENGTH = 16;
    private static final long ARM_RAM_LOWER = 0x20000000L;
    private static final long ARM_RAM_UPPER = 0x20010000L;

    private static final byte[] FIRMWARE_XOR_KEY = {
            0x47, 0x22, (byte) 0xC0, 0x52, 0x5D, 0x57, 0x48, (byte) 0x94,
            (byte) 0xB1, 0x60, 0x60, (byte) 0xDB, 0x6F, (byte) 0xE3, 0x4C, 0x7C,
            (byte) 0xD8, 0x4A, (byte) 0xD6, (byte) 0x8B, 0x30, (byte) 0xEC, 0x25, (byte) 0xE0,
            0x4C, (byte) 0xD9, 0x00, 0x7F, (byte) 0xBF, (byte) 0xE3, 0x54, 0x05,
            (byte) 0xE9, 0x3A, (byte) 0x97, 0x6B, (byte) 0xB0, 0x6E, 0x0C, (byte) 0xFB,
            (byte) 0xB1, 0x1A, (byte) 0xE2, (byte) 0xC9, (byte) 0xC1, 0x56, 0x47, (byte) 0xE9,
            (byte) 0xBA, (byte) 0xF1, 0x42, (byte) 0xB6, 0x67, 0x5F, 0x0F, (byte) 0x96,
            (byte) 0xF7, (byte) 0xC9, 0x3C, (byte) 0x84, 0x1B, 0x26, (byte) 0xE1, 0x4E,
            0x3B, 0x6F, 0x66, (byte) 0xE6, (byte) 0xA0, 0x6A, (byte) 0xB0, (byte) 0xBF,
            (byte) 0xC6, (byte) 0xA5, 0x70, 0x3A, (byte) 0xBA, 0x18, (byte) 0x9E, 0x27,
            0x1A, 0x53, 0x5B, 0x71, (byte) 0xB1, (byte) 0x94, 0x1E, 0x18,
            (byte) 0xF2, (byte) 0xD6, (byte) 0x81, 0x02, 0x22, (byte) 0xFD, 0x5A, 0x28,
            (byte) 0x91, (byte) 0xDB, (byte) 0xBA, 0x5D, 0x64, (byte) 0xC6, (byte) 0xFE, (byte) 0x86,
            (byte) 0x83, (byte) 0x9C, 0x50, 0x1C, 0x73, 0x03, 0x11, (byte) 0xD6,
            (byte) 0xAF, 0x30, (byte) 0xF4, 0x2C, 0x77, (byte) 0xB2, 0x7D, (byte) 0xBB,
            0x3F, 0x29, 0x28, 0x57, 0x22, (byte) 0xD6, (byte) 0x92, (byte) 0x8B
    };

    private final Path source;
    private final int fileSize;
    private final byte[] image;
    private final String format;
    private final String version;
    private final boolean crcVerified;

    private FirmwareImage(Path source, int fileSize, byte[] image, String format,
                          String version, boolean crcVerified) {
        this.source = source;
        this.fileSize = fileSize;
        this.image = image.clone();
        this.format = format;
        this.version = version;
        this.crcVerified = crcVerified;
    }

    public static FirmwareImage read(Path path) throws IOException {
        long size = Files.size(path);
        if (size < MIN_FILE_SIZE || size > MAX_FILE_SIZE) {
            throw new IOException("Firmware file must be between 16 KB and 2 MB.");
        }
        return parse(path, Files.readAllBytes(path));
    }

    static FirmwareImage parse(Path path, byte[] encoded) throws IOException {
        if (encoded.length < MIN_FILE_SIZE || encoded.length > MAX_FILE_SIZE) {
            throw new IOException("Firmware file must be between 16 KB and 2 MB.");
        }

        if (isRawFirmware(encoded)) {
            byte[] versionBytes = encoded.length >= VERSION_OFFSET + VERSION_LENGTH
                    ? Arrays.copyOfRange(encoded, VERSION_OFFSET, VERSION_OFFSET + VERSION_LENGTH)
                    : new byte[0];
            String version = asciiVersion(versionBytes);
            return new FirmwareImage(path, encoded.length, encoded, "Raw ARM firmware",
                    version.isEmpty() ? "not embedded" : version, false);
        }

        boolean crcVerified = false;
        int encodedLength = encoded.length;
        if (encoded.length >= 4) {
            int expected = littleEndianU16(encoded, encoded.length - 2);
            int actual = DfuProtocol.crc16(encoded, 0, encoded.length - 2);
            if (expected == actual) {
                crcVerified = true;
                encodedLength -= 2;
            }
        }

        byte[] decoded = xorFirmwareData(Arrays.copyOf(encoded, encodedLength));
        if (decoded.length < VERSION_OFFSET + VERSION_LENGTH) {
            throw new IOException("Unsupported firmware format: no ARM vector or Quansheng version block found.");
        }

        String version = asciiVersion(Arrays.copyOfRange(decoded, VERSION_OFFSET, VERSION_OFFSET + VERSION_LENGTH));
        if (version.isEmpty()) {
            throw new IOException("Unsupported firmware format: packed firmware has no valid version block.");
        }

        byte[] image = new byte[decoded.length - VERSION_LENGTH];
        System.arraycopy(decoded, 0, image, 0, VERSION_OFFSET);
        System.arraycopy(decoded, VERSION_OFFSET + VERSION_LENGTH, image, VERSION_OFFSET,
                decoded.length - VERSION_OFFSET - VERSION_LENGTH);
        return new FirmwareImage(path, encoded.length, image,
                crcVerified ? "Packed firmware (CRC verified)" : "Packed firmware (no CRC)",
                version, crcVerified);
    }

    private static boolean isRawFirmware(byte[] bytes) {
        if (bytes.length < 8) {
            return false;
        }
        long stackPointer = Integer.toUnsignedLong(ByteBuffer.wrap(bytes, 0, 4)
                .order(ByteOrder.LITTLE_ENDIAN).getInt());
        return stackPointer >= ARM_RAM_LOWER && stackPointer <= ARM_RAM_UPPER;
    }

    private static String asciiVersion(byte[] bytes) {
        int length = 0;
        while (length < bytes.length && bytes[length] != 0) {
            int value = Byte.toUnsignedInt(bytes[length]);
            if (value < 0x20 || value > 0x7e) {
                return "";
            }
            length++;
        }
        return length == 0 ? "" : new String(bytes, 0, length, StandardCharsets.US_ASCII);
    }

    static byte[] xorFirmwareData(byte[] data) {
        byte[] decoded = data.clone();
        for (int i = 0; i < decoded.length; i++) {
            decoded[i] ^= FIRMWARE_XOR_KEY[i % FIRMWARE_XOR_KEY.length];
        }
        return decoded;
    }

    private static int littleEndianU16(byte[] bytes, int offset) {
        return Byte.toUnsignedInt(bytes[offset]) | Byte.toUnsignedInt(bytes[offset + 1]) << 8;
    }

    public void assertFitsTarget(DfuProtocol.Target target) throws IOException {
        if (target == null) {
            throw new IOException("The detected bootloader is not in the supported firmware allowlist.");
        }
        if (image.length < MIN_FILE_SIZE) {
            throw new IOException("Firmware image is too small to be a complete supported firmware (minimum 16 KB).");
        }
        if (target == DfuProtocol.Target.K5_LEGACY && image.length > 0xF000) {
            throw new IOException("Firmware image is too large for the UV-K5 V1/V2 bootloader (" +
                    image.length + " > 61440 bytes).");
        }
        if ((target == DfuProtocol.Target.K5_V3 || target == DfuProtocol.Target.K1) && image.length > 0x18000) {
            throw new IOException("Firmware image is too large for this radio family (" +
                    image.length + " > 98304 bytes).");
        }
    }

    public Path source() {
        return source;
    }

    public int fileSize() {
        return fileSize;
    }

    public byte[] image() {
        return image.clone();
    }

    public String format() {
        return format;
    }

    public String version() {
        return version;
    }

    public boolean crcVerified() {
        return crcVerified;
    }
}
