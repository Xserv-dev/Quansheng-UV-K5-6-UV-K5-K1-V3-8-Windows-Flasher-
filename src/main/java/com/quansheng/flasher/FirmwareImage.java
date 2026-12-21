package com.quansheng.flasher;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.CRC32;

public final class FirmwareImage {
    private static final int MIN_FILE_SIZE = 0x4000;
    private static final int MAX_FILE_SIZE = 2 * 1024 * 1024;
    private static final int MAX_MODERN_IMAGE_SIZE = 0x1D800;
    private static final int ASSET_ZONE_SIZE = 0x4000;
    private static final int ASSET_HEADER_SIZE = 32;
    private static final int PACKAGE_TRAILER_SIZE = 16;
    private static final long ASSET_MAGIC = 0x31415746L;
    private static final long PACKAGE_TRAILER_MAGIC = 0x54415746L;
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
    private final byte[] assetPack;

    private FirmwareImage(Path source, int fileSize, byte[] image, String format,
                          String version, boolean crcVerified, byte[] assetPack) {
        this.source = source;
        this.fileSize = fileSize;
        this.image = image.clone();
        this.format = format;
        this.version = version;
        this.crcVerified = crcVerified;
        this.assetPack = assetPack == null ? null : assetPack.clone();
    }

    public static FirmwareImage read(Path path) throws IOException {
        long size = Files.size(path);
        if (size < MIN_FILE_SIZE || size > MAX_FILE_SIZE) {
            throw new IOException("Firmware file must be between 16 KB and 2 MB.");
        }
        return parse(path, Files.readAllBytes(path));
    }

    public static FirmwareImage readBundledF4hwn() throws IOException {
        try (InputStream input = FirmwareImage.class.getResourceAsStream("/firmware/f4hwn.bin")) {
            if (input == null) {
                throw new IOException("The bundled F4HWN firmware is missing. Rebuild the flasher from the firmware workspace.");
            }
            FirmwareImage image = parse(Path.of("Bundled F4HWN firmware v4.3.bin"), input.readAllBytes());
            image.assertFitsTarget(DfuProtocol.Target.K5_LEGACY);
            return image;
        }
    }

    static FirmwareImage parse(Path path, byte[] encoded) throws IOException {
        if (encoded.length < MIN_FILE_SIZE || encoded.length > MAX_FILE_SIZE) {
            throw new IOException("Firmware file must be between 16 KB and 2 MB.");
        }

        FirmwareImage bundle = parseAssetBundle(path, encoded);
        if (bundle != null) {
            return bundle;
        }

        if (isRawFirmware(encoded)) {
            byte[] versionBytes = encoded.length >= VERSION_OFFSET + VERSION_LENGTH
                    ? Arrays.copyOfRange(encoded, VERSION_OFFSET, VERSION_OFFSET + VERSION_LENGTH)
                    : new byte[0];
            String version = asciiVersion(versionBytes);
            return new FirmwareImage(path, encoded.length, encoded, "Raw ARM firmware",
                    version.isEmpty() ? "not embedded" : version, false, null);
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
                version, crcVerified, null);
    }

    private static FirmwareImage parseAssetBundle(Path path, byte[] encoded) throws IOException {
        if (encoded.length < PACKAGE_TRAILER_SIZE ||
                readU32(encoded, encoded.length - PACKAGE_TRAILER_SIZE) != PACKAGE_TRAILER_MAGIC) {
            return null;
        }

        int trailerOffset = encoded.length - PACKAGE_TRAILER_SIZE;
        long imageSizeLong = readU32(encoded, trailerOffset + 4);
        long packSizeLong = readU32(encoded, trailerOffset + 8);
        long packageCrc = readU32(encoded, trailerOffset + 12);
        if (imageSizeLong < MIN_FILE_SIZE || imageSizeLong > MAX_MODERN_IMAGE_SIZE ||
                packSizeLong < ASSET_HEADER_SIZE || packSizeLong > ASSET_ZONE_SIZE ||
                imageSizeLong + packSizeLong + PACKAGE_TRAILER_SIZE != encoded.length) {
            throw new IOException("Invalid F4HWN firmware/assets package lengths.");
        }

        int imageSize = (int) imageSizeLong;
        int packSize = (int) packSizeLong;
        byte[] image = Arrays.copyOfRange(encoded, 0, imageSize);
        byte[] assetPack = Arrays.copyOfRange(encoded, imageSize, imageSize + packSize);
        if (!isRawFirmware(image)) {
            throw new IOException("F4HWN package does not contain a valid raw ARM firmware image.");
        }
        if (readU32(assetPack, 0) != ASSET_MAGIC ||
                readU16(assetPack, 4) != 1 ||
                readU16(assetPack, 6) != ASSET_HEADER_SIZE ||
                readU32(assetPack, 8) != packSize - ASSET_HEADER_SIZE) {
            throw new IOException("Invalid FWA1 external asset pack header.");
        }

        long payloadCrc = readU32(assetPack, 12);
        if (crc32(assetPack, ASSET_HEADER_SIZE, packSize - ASSET_HEADER_SIZE) != payloadCrc) {
            throw new IOException("FWA1 external asset pack CRC does not match.");
        }
        if (crc32(encoded, 0, trailerOffset) != packageCrc) {
            throw new IOException("F4HWN firmware/assets package CRC does not match.");
        }

        byte[] packedBuildId = Arrays.copyOfRange(assetPack, 16, ASSET_HEADER_SIZE);
        byte[] imageBuildId = findBuildId(image);
        if (imageBuildId == null || !Arrays.equals(packedBuildId, imageBuildId)) {
            throw new IOException("Firmware image and FWA1 assets have different build IDs.");
        }

        byte[] versionBytes = image.length >= VERSION_OFFSET + VERSION_LENGTH
                ? Arrays.copyOfRange(image, VERSION_OFFSET, VERSION_OFFSET + VERSION_LENGTH)
                : new byte[0];
        String version = asciiVersion(versionBytes);
        return new FirmwareImage(path, encoded.length, image,
                "FWA1/FWAT firmware + assets package (CRC verified)",
                version.isEmpty() ? "not embedded" : version, true, assetPack);
    }

    private static byte[] findBuildId(byte[] image) {
        for (int i = 0; i <= image.length - 32; i++) {
            if (readU32(image, i) == 4 && readU32(image, i + 4) == 16 &&
                    readU32(image, i + 8) == 3 &&
                    image[i + 12] == 'G' && image[i + 13] == 'N' &&
                    image[i + 14] == 'U' && image[i + 15] == 0) {
                return Arrays.copyOfRange(image, i + 16, i + 32);
            }
        }
        return null;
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

    private static int readU16(byte[] bytes, int offset) {
        return littleEndianU16(bytes, offset);
    }

    private static long readU32(byte[] bytes, int offset) {
        return Byte.toUnsignedLong(bytes[offset]) |
                Byte.toUnsignedLong(bytes[offset + 1]) << 8 |
                Byte.toUnsignedLong(bytes[offset + 2]) << 16 |
                Byte.toUnsignedLong(bytes[offset + 3]) << 24;
    }

    private static long crc32(byte[] bytes, int offset, int length) {
        CRC32 crc = new CRC32();
        crc.update(bytes, offset, length);
        return crc.getValue();
    }

    public void assertFitsTarget(DfuProtocol.Target target) throws IOException {
        if (target == null) {
            throw new IOException("The detected bootloader is not in the supported firmware allowlist.");
        }
        if (assetPack != null && target != DfuProtocol.Target.K5_V3 && target != DfuProtocol.Target.K1) {
            throw new IOException("FWA1/FWAT firmware/assets packages are supported only on UV-K5 V3 and UV-K1 radios.");
        }
        if (image.length < MIN_FILE_SIZE) {
            throw new IOException("Firmware image is too small to be a complete supported firmware (minimum 16 KB).");
        }
        if (target == DfuProtocol.Target.K5_LEGACY && image.length > 0xF000) {
            throw new IOException("Firmware image is too large for the UV-K5 V1/V2 bootloader (" +
                    image.length + " > 61440 bytes).");
        }
        if ((target == DfuProtocol.Target.K5_V3 || target == DfuProtocol.Target.K1) &&
                image.length > MAX_MODERN_IMAGE_SIZE) {
            throw new IOException("Firmware image is too large for this radio family (" +
                    image.length + " > " + MAX_MODERN_IMAGE_SIZE + " bytes).");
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

    public boolean hasAssetPack() {
        return assetPack != null;
    }

    public byte[] assetPack() {
        return assetPack == null ? new byte[0] : assetPack.clone();
    }
}
