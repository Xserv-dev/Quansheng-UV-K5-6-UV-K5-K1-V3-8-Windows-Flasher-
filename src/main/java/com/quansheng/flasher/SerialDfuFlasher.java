package com.quansheng.flasher;

import com.fazecast.jSerialComm.SerialPort;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class SerialDfuFlasher {
    private static final int BAUD_RATE = 38400;
    private static final int PAGE_SIZE = 256;
    private static final int MAX_PACKET_SIZE = 4096;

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
        try {
            Connection connection = new Connection(port);
            DeviceInfo device = waitForDeviceInfo(connection, 15_000);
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
            writeFirmware(connection, firmware.image(), progress);
            return device;
        } finally {
            port.closePort();
        }
    }

    private static SerialPort openPort(String portName) throws IOException {
        SerialPort port = SerialPort.getCommPort(portName);
        port.setBaudRate(BAUD_RATE);
        port.setNumDataBits(8);
        port.setNumStopBits(SerialPort.ONE_STOP_BIT);
        port.setParity(SerialPort.NO_PARITY);
        port.setFlowControl(SerialPort.FLOW_CONTROL_DISABLED);
        port.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 100, 3000);
        if (!port.openPort()) {
            throw new IOException("Could not open " + portName +
                    ". Check that it is connected and not used by another application.");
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
                version = new String(message.data(), 16, 16, StandardCharsets.US_ASCII)
                        .replace("\0", "").trim();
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

    private static void writeFirmware(Connection connection, byte[] image, ProgressListener progress)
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
            int percent = (pageIndex + 1) * 100 / pageCount;
            progress.update(percent, "Writing page " + (pageIndex + 1) + " of " + pageCount);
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
