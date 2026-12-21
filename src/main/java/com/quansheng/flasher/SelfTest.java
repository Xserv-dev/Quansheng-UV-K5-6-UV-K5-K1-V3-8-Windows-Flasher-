package com.quansheng.flasher;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;

final class SelfTest {
    private SelfTest() {
    }

    static void run() throws IOException {
        testLocalization();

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

        testScreenMirrorProtocol();
        testScreenMirrorAudioProtocol();
        testScreenMirrorKeyProtocol();
        testPortIdentityMatching();
        testAssetWritePacketSize();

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
        byte[] noisyBootloaderInfo = new byte[32];
        byte[] bootloaderVersion = "7.00.07".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bootloaderVersion, 0, noisyBootloaderInfo, 16, bootloaderVersion.length);
        noisyBootloaderInfo[16 + bootloaderVersion.length] = (byte) 0x80;
        String decodedBootloaderVersion =
                SerialDfuFlasher.decodeBootloaderVersion(noisyBootloaderInfo, 16, 16);
        check("7.00.07".equals(decodedBootloaderVersion) &&
                        DfuProtocol.targetForBootloader(decodedBootloaderVersion) == DfuProtocol.Target.K5_V3,
                "ignore non-ASCII padding after a supported bootloader version");
        byte[] noisyLegacyVersionInfo = new byte[32];
        byte[] noisyLegacyVersion = "2.00.06".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(noisyLegacyVersion, 0, noisyLegacyVersionInfo, 16, noisyLegacyVersion.length);
        noisyLegacyVersionInfo[23] = (byte) 0x80;
        noisyLegacyVersionInfo[24] = '4';
        String decodedLegacyVersion =
                SerialDfuFlasher.decodeBootloaderVersion(noisyLegacyVersionInfo, 16, 16);
        check("2.00.064".equals(decodedLegacyVersion) &&
                        DfuProtocol.targetForBootloader(decodedLegacyVersion) == DfuProtocol.Target.K5_LEGACY,
                "normalize the known invalid byte in legacy bootloader version 2.00.064");
        byte[] suffixedBootloaderInfo = new byte[32];
        System.arraycopy("7.00.07X".getBytes(StandardCharsets.US_ASCII), 0,
                suffixedBootloaderInfo, 16, 8);
        String suffixedVersion = SerialDfuFlasher.decodeBootloaderVersion(suffixedBootloaderInfo, 16, 16);
        check(DfuProtocol.targetForBootloader(suffixedVersion) == null,
                "do not normalize unknown ASCII bootloader suffixes");
        byte[] embeddedNoiseInfo = new byte[32];
        System.arraycopy(bootloaderVersion, 0, embeddedNoiseInfo, 16, bootloaderVersion.length);
        embeddedNoiseInfo[23] = (byte) 0x80;
        embeddedNoiseInfo[24] = 'X';
        String embeddedNoiseVersion = SerialDfuFlasher.decodeBootloaderVersion(embeddedNoiseInfo, 16, 16);
        check(DfuProtocol.targetForBootloader(embeddedNoiseVersion) == null,
                "do not ignore non-ASCII bytes before printable version suffixes");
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

        FirmwareImage bundledF4hwn = FirmwareImage.readBundledF4hwn();
        check(bundledF4hwn.image().length > 0 && bundledF4hwn.image().length <= 0xF000 &&
                        !bundledF4hwn.hasAssetPack(),
                "bundled custom F4HWN legacy firmware resource");
        bundledF4hwn.assertFitsTarget(DfuProtocol.Target.K5_LEGACY);

        byte[] packagedBundle = assetBundle(120_620, 12_919);
        FirmwareImage bundle = FirmwareImage.parse(Path.of("f4hwn.cechwn.bin"), packagedBundle);
        check(bundle.hasAssetPack() && bundle.fileSize() == 133_587 &&
                        bundle.image().length == 120_620 && bundle.assetPack().length == 12_951 &&
                        bundle.crcVerified(),
                "FWA1/FWAT bundle parsing and integrity checks");
        bundle.assertFitsTarget(DfuProtocol.Target.K5_V3);
        bundle.assertFitsTarget(DfuProtocol.Target.K1);
        assertRejected(() -> bundle.assertFitsTarget(DfuProtocol.Target.K5_LEGACY));
        byte[] corruptBundle = packagedBundle.clone();
        corruptBundle[120_620 + 32] ^= 1;
        assertRejected(() -> FirmwareImage.parse(Path.of("corrupt-cechwn.bin"), corruptBundle));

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
        assertTargetSize(0x1D800, DfuProtocol.Target.K5_V3);
        assertTargetSize(0x1D800, DfuProtocol.Target.K1);
        assertRejected(() -> FirmwareImage.parse(Path.of("small.bin"), new byte[8]));
        assertRejected(() -> assertTargetSize(0xF001, DfuProtocol.Target.K5_LEGACY));
        assertRejected(() -> assertTargetSize(0x1D801, DfuProtocol.Target.K5_V3));
        assertRejected(() -> assertTargetSize(0x1D801, DfuProtocol.Target.K1));
        assertRejected(() -> assertTargetSize(0x4100, null));
    }

    private static void testLocalization() {
        check("Funkgerät".equals(UiText.text("Radio", UiText.Language.GERMAN)),
                "German UI translation");
        check("对讲机".equals(UiText.text("Radio", UiText.Language.CHINESE)),
                "Simplified Chinese UI translation");
        check("無線機".equals(UiText.text("Radio", UiText.Language.JAPANESE)),
                "Japanese UI translation");
        check("Erkanntes Funkgerät: COM3 | Bootloader 7.00.07".equals(
                        UiText.text("Detected radio: COM3 | bootloader 7.00.07",
                                UiText.Language.GERMAN)),
                "German detected-radio template");
        check("Quansheng-Bildschirmspiegelung — 60 FPS".equals(
                        UiText.text("Quansheng Screen Mirror — 60 FPS",
                                UiText.Language.GERMAN)),
                "German screen-mirror status template");
        check("Bundled F4HWN Custom v4.3 | 61.420 Bytes | nur UV-K5 V1/V2".equals(
                        UiText.text("Bundled F4HWN Custom v4.3 | 61,420 bytes | UV-K5 V1/V2 only",
                                UiText.Language.GERMAN)),
                "German firmware metadata template");
        check("Schreibe Seite 2 von 9".equals(
                        UiText.text("Writing page 2 of 9", UiText.Language.GERMAN)),
                "German firmware progress template");
        check("Raw | 61.420 Bytes | Test image".equals(
                        UiText.text("Raw | 61,420 bytes | Test image", UiText.Language.GERMAN)),
                "generic firmware metadata template");
    }

    private static void testPortIdentityMatching() {
        SerialDfuFlasher.PortIdentity original = new SerialDfuFlasher.PortIdentity("radio-serial", "1-2.3");
        check(original.matches(new SerialDfuFlasher.PortIdentity("radio-serial", "1-2.4")),
                "match the radio after its serial port name changes");
        check(original.matches(new SerialDfuFlasher.PortIdentity("", "1-2.3")),
                "match the radio by USB port location when serial number is unavailable");
        check(!original.matches(new SerialDfuFlasher.PortIdentity("other-radio", "1-2.5")),
                "do not retry unrelated serial devices");
        check(!new SerialDfuFlasher.PortIdentity("", "").matches(
                        new SerialDfuFlasher.PortIdentity("", "")),
                "do not match a replacement port without stable identity");
    }

    private static void testAssetWritePacketSize() {
        byte[] assets = new byte[512];
        int timestamp = 0x12345678;
        byte[] packet = SerialDfuFlasher.buildAssetWritePacket(assets, 0,
                SerialDfuFlasher.ASSET_WRITE_CHUNK_SIZE, timestamp);
        check(packet.length <= 224 && packet.length < 256,
                "asset writes leave headroom in the radio's UART DMA ring");

        DfuProtocol.Message message = DfuProtocol.parsePacket(packet, true);
        ByteBuffer payload = ByteBuffer.wrap(message.data()).order(ByteOrder.LITTLE_ENDIAN);
        check(message.type() == 0x0754 && payload.get() == (byte) 0xff && payload.get() == 0 &&
                        payload.getInt() == 0 &&
                        Short.toUnsignedInt(payload.getShort()) == SerialDfuFlasher.ASSET_WRITE_CHUNK_SIZE &&
                        payload.getInt() == timestamp && payload.remaining() == SerialDfuFlasher.ASSET_WRITE_CHUNK_SIZE,
                "asset write request packet layout");
    }

    private static byte[] assetBundle(int imageSize, int payloadSize) {
        byte[] image = validRaw(new byte[imageSize]);
        byte[] buildId = new byte[16];
        for (int i = 0; i < buildId.length; i++) {
            buildId[i] = (byte) (i + 1);
        }
        System.arraycopy("TEST FW V1".getBytes(StandardCharsets.US_ASCII), 0, image, 0x2000, 10);
        ByteBuffer note = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        note.putInt(4).putInt(16).putInt(3).put(new byte[]{'G', 'N', 'U', 0}).put(buildId);
        System.arraycopy(note.array(), 0, image, 0x3000, note.capacity());

        byte[] payload = new byte[payloadSize];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i * 17);
        }
        ByteBuffer pack = ByteBuffer.allocate(32 + payload.length).order(ByteOrder.LITTLE_ENDIAN);
        pack.putInt(0x31415746).putShort((short) 1).putShort((short) 32)
                .putInt(payload.length).putInt((int) crc32(payload)).put(buildId).put(payload);

        ByteBuffer bundle = ByteBuffer.allocate(image.length + pack.capacity() + 16)
                .order(ByteOrder.LITTLE_ENDIAN);
        bundle.put(image).put(pack.array());
        int trailerOffset = bundle.position();
        bundle.putInt(0x54415746).putInt(image.length).putInt(pack.capacity());
        bundle.putInt((int) crc32(Arrays.copyOf(bundle.array(), trailerOffset)));
        return bundle.array();
    }

    private static long crc32(byte[] bytes) {
        CRC32 crc = new CRC32();
        crc.update(bytes);
        return crc.getValue();
    }

    private static void testFirmwarePresets() {
        FirmwarePresets.Preset f4hwn = findPreset("armel/uv-k5-firmware-custom");
        FirmwarePresets.Preset fusion = findPreset("armel/uv-k1-k5v3-firmware-custom");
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
        check(!cec.requiresExternalFlasher(), "CEC firmware/assets package can use the built-in workflow");
        check(!fusion.requiresExternalFlasher(), "Fusion firmware/assets package can use the built-in workflow");
        check(f4hwn.supports(DfuProtocol.Target.K5_LEGACY) &&
                        !f4hwn.supports(DfuProtocol.Target.K1) &&
                        cec.supports(DfuProtocol.Target.K1) && fusion.supports(DfuProtocol.Target.K1),
                "preset model-family compatibility");
    }

    private static void testScreenMirrorProtocol() {
        ScreenMirrorProtocol protocol = new ScreenMirrorProtocol();
        byte[] fullFrame = new byte[6 + 1024];
        fullFrame[0] = (byte) 0xaa;
        fullFrame[1] = 0x55;
        fullFrame[2] = 0x01;
        fullFrame[3] = 0x04;
        fullFrame[4] = 0x00;
        for (int i = 0; i < 1024; i++) {
            fullFrame[5 + i] = (byte) i;
        }
        fullFrame[fullFrame.length - 1] = 0x0a;
        check(protocol.accept(Arrays.copyOfRange(fullFrame, 0, 3), 3).isEmpty(),
                "buffer partial mirror frame header");
        List<byte[]> initialFrames = protocol.accept(
                Arrays.copyOfRange(fullFrame, 3, fullFrame.length), fullFrame.length - 3);
        check(initialFrames.size() == 1 && Arrays.equals(
                        Arrays.copyOfRange(fullFrame, 5, 5 + 1024), initialFrames.get(0)),
                "decode a full screen snapshot");

        byte[] delta = new byte[]{
                (byte) 0xf0, (byte) 0xaa, 0x55, 0x02, 0x00, 0x09,
                0x05, 11, 12, 13, 14, 15, 16, 17, 18, 0x0a
        };
        List<byte[]> changedFrames = protocol.accept(delta, delta.length);
        check(changedFrames.size() == 1 && changedFrames.get(0)[40] == 11 &&
                        changedFrames.get(0)[47] == 18 && changedFrames.get(0)[39] == fullFrame[44],
                "apply V3-marked delta screen updates");

        byte[] invalidDelta = Arrays.copyOf(delta, delta.length);
        invalidDelta[6] = (byte) 0x80;
        check(protocol.accept(invalidDelta, invalidDelta.length).isEmpty(),
                "reject screen delta blocks outside the LCD framebuffer");

        ScreenMirrorProtocol pageProtocol = new ScreenMirrorProtocol();
        byte[] pageFrame = new byte[6 + 1024];
        pageFrame[0] = (byte) 0xaa;
        pageFrame[1] = 0x55;
        pageFrame[2] = 0x03;
        pageFrame[3] = 0x04;
        pageFrame[4] = 0x00;
        pageFrame[5] = 0x01;
        pageFrame[5 + 9] = 0x04;
        pageFrame[5 + 7 * 128 + 127] = (byte) 0x80;
        pageFrame[pageFrame.length - 1] = 0x0a;
        List<byte[]> pageFrames = pageProtocol.accept(pageFrame, pageFrame.length);
        check(pageFrames.size() == 1 && pageFrames.get(0)[0] == 0x01 &&
                        pageFrames.get(0)[33] == 0x02 &&
                        pageFrames.get(0)[1023] == (byte) 0x80,
                "convert legacy LCD pages to the mirror framebuffer layout");

        byte[] pageDelta = new byte[]{
                (byte) 0xaa, 0x55, 0x04, 0x00, 0x09,
                0x00, 0x02, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x0a
        };
        List<byte[]> changedPageFrames = pageProtocol.accept(pageDelta, pageDelta.length);
        check(changedPageFrames.size() == 1 && changedPageFrames.get(0)[0] == 0x00 &&
                        changedPageFrames.get(0)[16] == 0x01 &&
                        changedPageFrames.get(0)[33] == 0x02,
                "apply page-layout delta blocks before rendering");

        pageDelta[5] = (byte) 0x80;
        check(pageProtocol.accept(pageDelta, pageDelta.length).isEmpty(),
                "reject page-layout delta blocks outside the LCD framebuffer");
    }

    private static void testScreenMirrorKeyProtocol() throws IOException {
        check(Arrays.equals(ScreenMirrorWindow.buildKeyPacket(0x0b, false),
                        new byte[]{(byte) 0xaa, 0x55, 0x03, 0x0b}),
                "build a short V3 keypad command");
        check(Arrays.equals(ScreenMirrorWindow.buildKeyPacket(0x0a, true),
                        new byte[]{(byte) 0xaa, 0x55, 0x04, 0x0a}),
                "build a long V3 keypad command");
        check(Arrays.equals(ScreenMirrorWindow.buildKeyPacket(0x12, false),
                        new byte[]{(byte) 0xaa, 0x55, 0x03, 0x12}),
                "build a short F1 side-key command");
        check(Arrays.equals(ScreenMirrorWindow.buildKeyPacket(0x11, true),
                        new byte[]{(byte) 0xaa, 0x55, 0x04, 0x11}),
                "build a long F2 side-key command");
        check(Arrays.equals(ScreenMirrorWindow.buildKeyPacket(0x10, false),
                        new byte[]{(byte) 0xaa, 0x55, 0x03, 0x10}),
                "build a single experimental PTT command");
        assertRejected(() -> ScreenMirrorWindow.buildKeyPacket(0x10, true));
        assertRejected(() -> ScreenMirrorWindow.buildKeyPacket(0x13, false));
    }

    private static void testScreenMirrorAudioProtocol() {
        List<ScreenMirrorProtocol.AudioFrame> audioFrames = new java.util.ArrayList<>();
        ScreenMirrorProtocol protocol = new ScreenMirrorProtocol(audioFrames::add);
        byte[] routeCommand = { (byte) 0xab, (byte) 0xcd, 0x17, 0x01, 0x20, 0x38 };
        byte[] audioFrame = {
                (byte) 0xa5, 0x5a, 0x44, 0x02, 0x34, 0x12, 0x02,
                0x00, (byte) 0xf8, (byte) 0xff, (byte) 0x85
        };
        byte[] input = new byte[routeCommand.length + audioFrame.length];
        System.arraycopy(routeCommand, 0, input, 0, routeCommand.length);
        System.arraycopy(audioFrame, 0, input, routeCommand.length, audioFrame.length);

        check(protocol.accept(input, 5).isEmpty(), "buffer a partial KScope audio stream");
        check(protocol.accept(Arrays.copyOfRange(input, 5, input.length), input.length - 5).isEmpty(),
                "consume KScope command and decode audio without a screen frame");
        check(audioFrames.size() == 1 && audioFrames.get(0).sampleRate() == 9600 &&
                        Arrays.equals(audioFrames.get(0).samples(), new short[]{0, 2047}),
                "decode packed 12-bit KScope audio samples");

        byte[] radioRoute = ScreenMirrorWindow.buildAudioRoutePacket(false);
        byte[] pcRoute = ScreenMirrorWindow.buildAudioRoutePacket(true);
        check(Arrays.equals(radioRoute,
                        new byte[]{(byte) 0xab, (byte) 0xcd, 0x17, 0x01, 0x20, 0x38}),
                "build the radio-speaker audio-routing command");
        check(Arrays.equals(pcRoute,
                        new byte[]{(byte) 0xab, (byte) 0xcd, 0x17, 0x01, 0x40, 0x58}),
                "build the PC USB-audio routing command");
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
