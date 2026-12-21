package com.quansheng.flasher;

import com.fazecast.jSerialComm.SerialPort;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

public final class SerialDfuFlasher {
    private static final int BAUD_RATE = 38400;
    private static final int PAGE_SIZE = 256;
    private static final int MAX_PACKET_SIZE = 4096;
    private static final int APP_SESSION_START = 0x0514;
    private static final int APP_VERSION_INFO = 0x0515;
    private static final int ASSET_INFO = 0x0750;
    private static final int ASSET_INFO_REPLY = 0x0751;
    private static final int ASSET_ERASE = 0x0752;
    private static final int ASSET_ERASE_REPLY = 0x0753;
    private static final int ASSET_WRITE = 0x0754;
    private static final int ASSET_WRITE_REPLY = 0x0755;
    private static final int ASSET_VALIDATE = 0x0756;
    private static final int ASSET_VALIDATE_REPLY = 0x0757;
    static final int ASSET_WRITE_CHUNK_SIZE = 200; // Keep asset frames below the radio's 256-byte UART DMA buffer.
    private static final int ASSET_HEADER_SIZE = 32;
    private static final long APP_RECONNECT_TIMEOUT_MS = 60_000;

    private SerialDfuFlasher() {
    }

    public record PortChoice(String name, String description) {
        @Override
        public String toString() {
            return description.isBlank() || description.equals(name)
                    ? name : name + " — " + description;
        }
    }

    public record DeviceInfo(String version, String model, DfuProtocol.Target target) {
    }

    @FunctionalInterface
    public interface ProgressListener {
        void update(int percentage, String message);
    }

    public static List<PortChoice> listPorts() {
        List<PortChoice> ports = new ArrayList<>();
        for (SerialPort port : SerialPort.getCommPorts()) {
            String name = port.getSystemPortName();
            String description = port.getDescriptivePortName();
            ports.add(new PortChoice(name, description == null ? "" : description.trim()));
        }
        ports.sort(Comparator.comparing(PortChoice::name));
        return ports;
    }

    public static DeviceInfo detect(String portName) throws IOException {
        SerialPort port = openPort(portName);
        try {
            return waitForDeviceInfo(new Connection(port), 15_000);
        } finally {
            port.closePort();
        }
    }

    public static DeviceInfo flash(String portName, String expectedVersion, String selection,
                                   FirmwareImage firmware, ProgressListener progress) throws IOException {
        SerialPort port = openPort(portName);
        PortIdentity portIdentity;
        DeviceInfo device;
        try {
            portIdentity = PortIdentity.from(port);
            Connection connection = new Connection(port);
            device = waitForDeviceInfo(connection, 15_000);
            if (!device.version().equals(expectedVersion)) {
                throw new IOException("The radio on this port changed after detection. Detect it again before flashing.");
            }
            if (!DfuProtocol.selectionMatches(device.version(), selection)) {
                throw new IOException("Selected model does not match the detected bootloader. No firmware was written.");
            }
            firmware.assertFitsTarget(device.target());

            progress.update(0, "Confirming bootloader handshake…");
            startHandshake(connection, device.version());
            progress.update(0, "Bootloader ready; writing firmware pages…");
            writeFirmware(connection, firmware.image(), progress, firmware.hasAssetPack() ? 70 : 100);
        } finally {
            port.closePort();
        }
        if (firmware.hasAssetPack()) {
            try {
                installAssetPack(portName, portIdentity, firmware.assetPack(), progress);
            } catch (IOException failure) {
                throw new PartialFlashException("The internal firmware image was written, but external asset " +
                        "installation did not complete. Keep the radio powered and connected, then finish the " +
                        "asset installation with UV Studio using the original package. " + failure.getMessage(),
                        failure);
            }
        }
        return device;
    }

    static SerialPort openPort(String portName) throws IOException {
        SerialPort port = SerialPort.getCommPort(portName);
        port.setBaudRate(BAUD_RATE);
        port.setNumDataBits(8);
        port.setNumStopBits(SerialPort.ONE_STOP_BIT);
        port.setParity(SerialPort.NO_PARITY);
        port.setFlowControl(SerialPort.FLOW_CONTROL_DISABLED);
        port.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 100, 3000);
        if (!port.openPort()) {
            throw new IOException("Could not open " + portName +
                    ". Check that it is connected and not used by another application. If the radio just rebooted " +
                    "from DFU mode, refresh the COM-port list; normal firmware may use a different port.");
        }
        port.clearDTR();
        port.clearRTS();
        port.flushIOBuffers();
        return port;
    }

    private static DeviceInfo waitForDeviceInfo(Connection connection, long timeoutMillis) throws IOException {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        int broadcasts = 0;
        String version = "";
        while (System.nanoTime() < deadline) {
            for (DfuProtocol.Message message : connection.receive(200)) {
                if (message.type() != DfuProtocol.DEVICE_INFO || message.data().length < 32) {
                    continue;
                }
                version = decodeBootloaderVersion(message.data(), 16, 16);
                broadcasts++;
                if (broadcasts >= 2 && !version.isEmpty()) {
                    DfuProtocol.Target target = DfuProtocol.targetForBootloader(version);
                    if (target == null) {
                        throw new IOException("Unsupported bootloader version " + version + ". Flashing is blocked.");
                    }
                    return new DeviceInfo(version, DfuProtocol.modelName(version), target);
                }
            }
        }
        if (!version.isEmpty()) {
            throw new IOException("Only received " + broadcasts + " bootloader broadcasts (version " +
                    version + "); retry detection.");
        }
        throw new IOException("No bootloader response. Check the COM port and put the radio into its firmware-update mode.");
    }

    static String decodeBootloaderVersion(byte[] data, int offset, int length) {
        if (offset < 0 || length < 0 || offset > data.length) {
            throw new IllegalArgumentException("Invalid bootloader version field.");
        }
        int end = offset + Math.min(length, data.length - offset);
        while (end > offset) {
            int value = Byte.toUnsignedInt(data[end - 1]);
            if (value == 0 || value <= 0x20 || value > 0x7e) {
                end--;
            } else {
                break;
            }
        }
        char[] version = new char[end - offset];
        for (int i = offset; i < end; i++) {
            int value = Byte.toUnsignedInt(data[i]);
            version[i - offset] = value < 0x20 || value > 0x7e ? '\ufffd' : (char) value;
        }
        String decoded = new String(version).trim();
        return decoded.equals("2.00.06\ufffd4") ? "2.00.064" : decoded;
    }

    private static void startHandshake(Connection connection, String version) throws IOException {
        byte[] versionText = version.substring(0, Math.min(4, version.length())).getBytes(StandardCharsets.US_ASCII);
        byte[] hello = new byte[4];
        System.arraycopy(versionText, 0, hello, 0, versionText.length);

        int sent = 0;
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (sent < 3 && System.nanoTime() < deadline) {
            for (DfuProtocol.Message message : connection.receive(200)) {
                if (message.type() == DfuProtocol.DEVICE_INFO) {
                    connection.send(DfuProtocol.buildPacket(DfuProtocol.VERSION_HANDSHAKE, hello));
                    sent++;
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Flashing was interrupted before any firmware page was sent.", interrupted);
                    }
                    break;
                }
            }
        }
        if (sent < 3) {
            throw new IOException("Bootloader handshake incomplete (" + sent + "/3). No firmware was written.");
        }
        connection.receive(100);
    }

    private static void writeFirmware(Connection connection, byte[] image, ProgressListener progress,
                                       int completionPercentage)
            throws IOException {
        int pageCount = (image.length + PAGE_SIZE - 1) / PAGE_SIZE;
        if (pageCount < 1 || pageCount > 0xffff) {
            throw new IOException("Firmware page count is invalid.");
        }
        int timestamp = (int) Instant.now().getEpochSecond();

        for (int pageIndex = 0; pageIndex < pageCount; pageIndex++) {
            byte[] chunk = new byte[PAGE_SIZE];
            int offset = pageIndex * PAGE_SIZE;
            int copyLength = Math.min(PAGE_SIZE, image.length - offset);
            System.arraycopy(image, offset, chunk, 0, copyLength);

            ByteBuffer pageData = ByteBuffer.allocate(12 + PAGE_SIZE).order(ByteOrder.LITTLE_ENDIAN);
            pageData.putInt(timestamp);
            pageData.putShort((short) pageIndex);
            pageData.putShort((short) pageCount);
            pageData.putInt(0);
            pageData.put(chunk);
            byte[] packet = DfuProtocol.buildPacket(DfuProtocol.FIRMWARE_PAGE, pageData.array());

            boolean acknowledged = false;
            String lastError = "acknowledgement timeout";
            for (int attempt = 1; attempt <= 4 && !acknowledged; attempt++) {
                connection.send(packet);
                long deadline = System.nanoTime() + 3_000_000_000L;
                lastError = "acknowledgement timeout";
                while (System.nanoTime() < deadline) {
                    for (DfuProtocol.Message response : connection.receive(150)) {
                        if (response.type() != DfuProtocol.PAGE_RESPONSE || response.data().length < 8) {
                            continue;
                        }
                        int responseIndex = littleEndianU16(response.data(), 4);
                        if (responseIndex != pageIndex) {
                            continue;
                        }
                        int errorCode = littleEndianU16(response.data(), 6);
                        if (errorCode == 0) {
                            acknowledged = true;
                        } else {
                            lastError = "bootloader error 0x" + String.format("%04X", errorCode);
                        }
                        break;
                    }
                    if (acknowledged || !lastError.equals("acknowledgement timeout")) {
                        break;
                    }
                }
            }
            if (!acknowledged) {
                throw new IOException("Page " + (pageIndex + 1) + "/" + pageCount +
                        " failed after retries: " + lastError +
                        ". Do not power off; retry with the correct image.");
            }
            int percent = (pageIndex + 1) * completionPercentage / pageCount;
            progress.update(percent, "Writing page " + (pageIndex + 1) + " of " + pageCount);
        }
    }

    private static void installAssetPack(String portName, PortIdentity portIdentity, byte[] assetPack,
                                         ProgressListener progress)
            throws IOException {
        byte[] expectedHeader = Arrays.copyOf(assetPack, ASSET_HEADER_SIZE);
        byte[] expectedBuildId = Arrays.copyOfRange(expectedHeader, 16, ASSET_HEADER_SIZE);
        progress.update(71, "Waiting for the new firmware to start before installing assets…");
        ApplicationConnection application = waitForApplication(portName, portIdentity, progress);
        try {
            Connection connection = application.connection();
            int timestamp = application.timestamp();
            AssetInfo before = readAssetInfo(connection);
            if (before.slot() != before.runningSlot() || before.slot() == 0xff) {
                throw new IOException("The running firmware returned an invalid asset slot; assets were not erased.");
            }
            if (!Arrays.equals(before.firmwareBuildId(), expectedBuildId)) {
                throw new IOException("The running firmware build ID does not match the asset pack; assets were not erased.");
            }
            if (before.status() == 0 && before.loaded() &&
                    Arrays.equals(before.header(), expectedHeader)) {
                progress.update(100, "The matching external assets are already installed.");
                return;
            }

            progress.update(74, "Erasing the running firmware slot's external asset zone…");
            ByteBuffer eraseRequest = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN);
            eraseRequest.put((byte) 0xff).put((byte) 0).putInt(timestamp);
            connection.send(DfuProtocol.buildPacket(ASSET_ERASE, eraseRequest.array()));
            byte[] erased = awaitReply(connection, ASSET_ERASE_REPLY, 5_000).data();
            requireAssetStatus(erased, before.runningSlot(), "erase");

            int offset = 0;
            while (offset < assetPack.length) {
                int length = Math.min(ASSET_WRITE_CHUNK_SIZE, assetPack.length - offset);
                connection.send(buildAssetWritePacket(assetPack, offset, length, timestamp));
                byte[] written = awaitReply(connection, ASSET_WRITE_REPLY, 5_000).data();
                requireAssetStatus(written, before.runningSlot(), "write");
                offset += length;
                int percent = 76 + offset * 19 / assetPack.length;
                progress.update(percent, "Writing external assets (" + offset + " of " + assetPack.length + " bytes)");
            }

            progress.update(96, "Validating the installed asset pack…");
            connection.send(DfuProtocol.buildPacket(ASSET_VALIDATE, new byte[]{(byte) 0xff}));
            byte[] validated = awaitReply(connection, ASSET_VALIDATE_REPLY, 10_000).data();
            requireAssetStatus(validated, before.runningSlot(), "validation");

            AssetInfo after = readAssetInfo(connection);
            if (after.status() != 0 || !after.loaded() ||
                    !Arrays.equals(after.header(), expectedHeader) ||
                    !Arrays.equals(after.firmwareBuildId(), expectedBuildId)) {
                throw new IOException("The radio did not confirm the expected asset pack after validation.");
            }
            progress.update(100, "Firmware and external assets installed.");
        } finally {
            application.port().closePort();
        }
    }

    static byte[] buildAssetWritePacket(byte[] assetPack, int offset, int length, int timestamp) {
        ByteBuffer writeRequest = ByteBuffer.allocate(12 + length).order(ByteOrder.LITTLE_ENDIAN);
        writeRequest.put((byte) 0xff).put((byte) 0).putInt(offset)
                .putShort((short) length).putInt(timestamp)
                .put(assetPack, offset, length);
        return DfuProtocol.buildPacket(ASSET_WRITE, writeRequest.array());
    }

    private static ApplicationConnection waitForApplication(String portName, PortIdentity portIdentity,
                                                            ProgressListener progress)
            throws IOException {
        long deadline = System.nanoTime() + APP_RECONNECT_TIMEOUT_MS * 1_000_000L;
        IOException lastFailure = null;
        while (System.nanoTime() < deadline) {
            for (String candidatePort : applicationPortCandidates(portName, portIdentity)) {
                if (System.nanoTime() >= deadline) {
                    break;
                }
                SerialPort port = null;
                try {
                    port = openPort(candidatePort);
                    Connection connection = new Connection(port);
                    int timestamp = (int) Instant.now().getEpochSecond();
                    byte[] session = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(timestamp).array();
                    connection.send(DfuProtocol.buildPacket(APP_SESSION_START, session));
                    for (DfuProtocol.Message message : connection.receive(1_000)) {
                        if (message.type() == APP_VERSION_INFO && message.data().length >= 36) {
                            progress.update(73, "Connected to the new firmware; checking its asset support…");
                            return new ApplicationConnection(port, connection, timestamp);
                        }
                    }
                } catch (IOException failure) {
                    lastFailure = failure;
                }
                if (port != null) {
                    port.closePort();
                }
            }
            progress.update(71, "Waiting for the radio to reboot into the new firmware… " +
                    "If it remains in bootloader, power-cycle it now and keep the cable connected.");
            sleep(500);
        }
        String details = lastFailure == null ? "" : " Last reconnect error: " + lastFailure.getMessage();
        throw new IOException("The new firmware did not respond on " + portName +
                " in normal mode. Assets were not installed. If the radio remains in bootloader mode, power-cycle " +
                "it while keeping the cable connected; otherwise verify the serial connection and complete the " +
                "package installation with UV Studio." + details, lastFailure);
    }

    private static List<String> applicationPortCandidates(String preferredPort, PortIdentity identity) {
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        for (SerialPort candidate : SerialPort.getCommPorts()) {
            if (identity.matches(PortIdentity.from(candidate))) {
                candidates.add(candidate.getSystemPortName());
            }
        }
        if (candidates.isEmpty() && !identity.hasStableIdentifier()) {
            candidates.add(preferredPort);
        }
        return List.copyOf(candidates);
    }

    private static AssetInfo readAssetInfo(Connection connection) throws IOException {
        connection.send(DfuProtocol.buildPacket(ASSET_INFO, new byte[]{(byte) 0xff}));
        byte[] data = awaitReply(connection, ASSET_INFO_REPLY, 5_000).data();
        if (data.length < 52) {
            throw new IOException("The running firmware returned an incomplete asset-info response.");
        }
        return new AssetInfo(Byte.toUnsignedInt(data[0]), Byte.toUnsignedInt(data[1]),
                Byte.toUnsignedInt(data[2]), data[3] != 0,
                Arrays.copyOfRange(data, 4, 36), Arrays.copyOfRange(data, 36, 52));
    }

    private static DfuProtocol.Message awaitReply(Connection connection, int expectedType, long timeoutMillis)
            throws IOException {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            for (DfuProtocol.Message message : connection.receive(200)) {
                if (message.type() == expectedType) {
                    return message;
                }
            }
        }
        throw new IOException("Timed out waiting for firmware asset response 0x" +
                String.format("%04X", expectedType) + ".");
    }

    private static void requireAssetStatus(byte[] reply, int expectedSlot, String operation) throws IOException {
        if (reply.length < 2) {
            throw new IOException("The radio returned an incomplete asset " + operation + " response.");
        }
        int slot = Byte.toUnsignedInt(reply[0]);
        int status = Byte.toUnsignedInt(reply[1]);
        if (slot != expectedSlot || status != 0) {
            throw new IOException("External asset " + operation + " failed (slot " + slot +
                    ", status 0x" + String.format("%02X", status) + ").");
        }
    }

    private static void sleep(long millis) throws IOException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Asset installation was interrupted.", interrupted);
        }
    }

    private record ApplicationConnection(SerialPort port, Connection connection, int timestamp) {
    }

    record PortIdentity(String serialNumber, String location) {
        private static PortIdentity from(SerialPort port) {
            return new PortIdentity(normalize(port.getSerialNumber()), normalize(port.getPortLocation()));
        }

        boolean matches(PortIdentity candidate) {
            return (!serialNumber.isEmpty() && serialNumber.equals(candidate.serialNumber)) ||
                    (!location.isEmpty() && location.equalsIgnoreCase(candidate.location));
        }

        private boolean hasStableIdentifier() {
            return !serialNumber.isEmpty() || !location.isEmpty();
        }

        private static String normalize(String value) {
            return value == null ? "" : value.trim();
        }
    }

    private record AssetInfo(int slot, int status, int runningSlot, boolean loaded,
                             byte[] header, byte[] firmwareBuildId) {
    }

    public static final class PartialFlashException extends IOException {
        private PartialFlashException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static int littleEndianU16(byte[] bytes, int offset) {
        return Byte.toUnsignedInt(bytes[offset]) | Byte.toUnsignedInt(bytes[offset + 1]) << 8;
    }

    private static final class Connection {
        private final SerialPort port;
        private final DfuProtocol.StreamDecoder decoder = new DfuProtocol.StreamDecoder();

        private Connection(SerialPort port) {
            this.port = port;
        }

        private void send(byte[] packet) throws IOException {
            int written = port.writeBytes(packet, packet.length);
            if (written != packet.length) {
                throw new IOException("Serial write was incomplete (" + written + "/" + packet.length + " bytes).");
            }
        }

        private List<DfuProtocol.Message> receive(long waitMillis) throws IOException {
            long deadline = System.nanoTime() + waitMillis * 1_000_000L;
            while (System.nanoTime() < deadline) {
                int available = port.bytesAvailable();
                int requested = available > 0 ? Math.min(available, MAX_PACKET_SIZE) : 1;
                byte[] chunk = new byte[requested];
                int count = port.readBytes(chunk, requested);
                if (count < 0) {
                    throw new IOException("Serial read failed on " + port.getSystemPortName() + ".");
                }
                if (count > 0) {
                    List<DfuProtocol.Message> messages = decoder.accept(chunk, count);
                    if (!messages.isEmpty()) {
                        return messages;
                    }
                }
            }
            return List.of();
        }
    }
}
