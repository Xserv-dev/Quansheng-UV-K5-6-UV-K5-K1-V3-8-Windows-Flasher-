package com.quansheng.flasher;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;

final class SelfTest {
    private SelfTest() {
    }

    static void run() throws IOException {
        byte[] crcVector = "123456789".getBytes(StandardCharsets.US_ASCII);
        check(DfuProtocol.crc16(crcVector, 0, crcVector.length) == 0x31c3,
                "CRC-16/XMODEM test vector");

        byte[] payload = {1, 2, 3};
        byte[] packet = DfuProtocol.buildPacket(DfuProtocol.DEVICE_INFO, payload);
        DfuProtocol.Message decoded = DfuProtocol.parsePacket(packet, true);
        check(decoded.type() == DfuProtocol.DEVICE_INFO && Arrays.equals(payload, decoded.data()),
                "DFU packet round trip");

        DfuProtocol.StreamDecoder stream = new DfuProtocol.StreamDecoder();
        byte[] prefix = Arrays.copyOf(packet, 5);
        byte[] suffix = Arrays.copyOfRange(packet, 5, packet.length);
        check(stream.accept(prefix, prefix.length).isEmpty(), "partial frame buffering");
        check(stream.accept(suffix, suffix.length).size() == 1, "split frame decoding");

        check(DfuProtocol.targetForBootloader("2.00.06") == DfuProtocol.Target.K5_LEGACY,
                "legacy bootloader mapping");
        check(DfuProtocol.targetForBootloader("2.00.064") == DfuProtocol.Target.K5_LEGACY,
                "UV-K5 V1 bootloader 2.00.064 mapping");
        check("UV-K5 V1".equals(DfuProtocol.modelName("2.00.064")),
                "2.00.064 model label");
        check(DfuProtocol.selectionMatches("2.00.064", "UV-K5 V1/V2 (legacy)"),
                "2.00.064 model selection");
        check(DfuProtocol.targetForBootloader("2.00.0640") == null,
                "reject unlisted 2.00.064-prefixed bootloader");
        check(DfuProtocol.targetForBootloader("7.00.07") == DfuProtocol.Target.K5_V3,
                "K5 V3 bootloader mapping");
        check(DfuProtocol.targetForBootloader("7.03.01") == DfuProtocol.Target.K1,
                "K1 bootloader mapping");
        check(DfuProtocol.targetForBootloader("unknown") == null, "unknown bootloader rejection");
        check(DfuProtocol.targetForModelSelection("UV-K5 V1/V2 (legacy)") ==
                        DfuProtocol.Target.K5_LEGACY,
                "selected model target mapping");
        check(DfuProtocol.selectionMatches("2.00.06", "UV-K5 V1/V2 (legacy)"),
                "matching model selection");
        check(!DfuProtocol.selectionMatches("2.00.06", "UV-K1 (standard)"),
                "mismatched model selection");
        testFirmwarePresets();

        byte[] raw = new byte[0x4100];
        ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).putInt(0x20001000);
        System.arraycopy("TEST FW V1".getBytes(StandardCharsets.US_ASCII), 0, raw, 0x2000, 10);
        FirmwareImage rawImage = FirmwareImage.parse(Path.of("raw-test.bin"), raw);
        check(rawImage.format().equals("Raw ARM firmware") && rawImage.image().length == raw.length,
                "raw ARM firmware parsing");

        byte[] packedBody = new byte[0x4100];
        System.arraycopy("TEST PACKED V1".getBytes(StandardCharsets.US_ASCII), 0,
                packedBody, 0x2000, 14);
        byte[] packed = FirmwareImage.xorFirmwareData(packedBody);
        int crc = DfuProtocol.crc16(packed, 0, packed.length);
        byte[] packedWithCrc = Arrays.copyOf(packed, packed.length + 2);
        packedWithCrc[packed.length] = (byte) crc;
        packedWithCrc[packed.length + 1] = (byte) (crc >>> 8);
        FirmwareImage packedImage = FirmwareImage.parse(Path.of("packed-test.bin"), packedWithCrc);
        check(packedImage.format().equals("Packed firmware (CRC verified)") &&
                        packedImage.image().length == packedBody.length - 16 &&
                        packedImage.crcVerified(),
                "packed firmware parsing and CRC validation");

        rawImage.assertFitsTarget(DfuProtocol.Target.K5_LEGACY);
        assertTargetSize(0xF000, DfuProtocol.Target.K5_LEGACY);
        assertTargetSize(0x18000, DfuProtocol.Target.K1);
        assertRejected(() -> FirmwareImage.parse(Path.of("small.bin"), new byte[8]));
        assertRejected(() -> assertTargetSize(0xF001, DfuProtocol.Target.K5_LEGACY));
        assertRejected(() -> assertTargetSize(0x18001, DfuProtocol.Target.K1));
        assertRejected(() -> assertTargetSize(0x4100, null));
    }

    private static void testFirmwarePresets() {
        FirmwarePresets.Preset f4hwn = findPreset("armel/uv-k5-firmware-custom");
        FirmwarePresets.Preset egzumer = findPreset("egzumer/uv-k5-firmware-custom");
        FirmwarePresets.Preset vuurwerk = findPreset("Tokeloshe/vuurwerk-firmware");
        FirmwarePresets.Preset cec = findPreset("Xserv-dev/UVK5-K1V3-FIRMWARE-CUSTOM-CEC-F4HWN");

        check(FirmwarePresets.isAllowedAsset(f4hwn, "f4hwn.basic.packed.v4.3.bin", 61_226),
                "F4HWN packed preset asset");
        check(!FirmwarePresets.isAllowedAsset(f4hwn, "f4hwn.fusion.elf", 60_000),
                "reject non-firmware F4HWN asset");
        check(FirmwarePresets.isAllowedAsset(egzumer, "egzumer_v0.22.packed.bin", 60_346),
                "Egzumer preset asset");
        check(FirmwarePresets.isAllowedAsset(vuurwerk, "vuurwerk-v1.5.1.packed.bin", 60_234),
                "VUURWERK preset asset");
        check(FirmwarePresets.isAllowedAsset(cec, "f4hwn.cechwn.bin", 133_587),
                "CEC external-tool package asset");
        check(!FirmwarePresets.isAllowedAsset(cec, "f4hwn.cechwn.assets.bin", 12_951),
                "reject standalone CEC assets pack");
        check(cec.requiresExternalFlasher(), "CEC requires its vendor flashing workflow");
        check(f4hwn.supports(DfuProtocol.Target.K5_LEGACY) &&
                        !f4hwn.supports(DfuProtocol.Target.K1) &&
                        cec.supports(DfuProtocol.Target.K1),
                "preset model-family compatibility");
    }

    private static FirmwarePresets.Preset findPreset(String repository) {
        return FirmwarePresets.all().stream()
                .filter(preset -> preset.repository().equals(repository))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing firmware preset " + repository));
    }

    private static void assertTargetSize(int length, DfuProtocol.Target target) throws IOException {
        byte[] image = new byte[length];
        FirmwareImage.parse(Path.of("target-test.bin"), validRaw(image)).assertFitsTarget(target);
    }

    private static byte[] validRaw(byte[] image) {
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(0x20001000);
        return image;
    }

    private static void assertRejected(ThrowingAction action) throws IOException {
        try {
            action.run();
        } catch (IOException | IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected validation to reject the test input.");
    }

    private static void check(boolean condition, String description) {
        if (!condition) {
            throw new AssertionError("Failed: " + description);
        }
    }

    @FunctionalInterface
    private interface ThrowingAction {
        void run() throws IOException;
    }
}
