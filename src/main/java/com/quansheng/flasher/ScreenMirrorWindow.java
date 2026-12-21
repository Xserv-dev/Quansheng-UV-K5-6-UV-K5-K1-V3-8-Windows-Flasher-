package com.quansheng.flasher;

import com.fazecast.jSerialComm.SerialPort;

import javax.imageio.ImageIO;
import javax.sound.sampled.LineUnavailableException;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSeparator;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

final class ScreenMirrorWindow {
    private static final byte[] KEEPALIVE = {0x55, (byte) 0xaa, 0, 0};
    private static final int READ_BUFFER_SIZE = 4096;
    private static final long KEEPALIVE_INTERVAL_MS = 75;

    private final JFrame frame = new JFrame("Quansheng Screen Mirror");
    private final JLabel statusLabel = new JLabel("Connecting to radio screen stream…");
    private final JLabel firmwareNote = new JLabel(
            "<html>Requires screen streaming enabled in the radio firmware. " +
                    "UV-K5 V1/V2: F4HWN screenshot feature; UV-K5 V3: K5Viewer feature. " +
                    "Key, audio, and screen controls require compatible firmware; PC audio needs the USB-audio command support.</html>");
    private final JButton saveButton = new JButton("Save PNG…");
    private final ScreenPanel screenPanel = new ScreenPanel();
    private final List<JButton> keyButtons = new ArrayList<>();
    private final JToggleButton radioSoundButton = new AudioRouteButton("Radio sound", true);
    private final JToggleButton pcAudioButton = new AudioRouteButton("PC", false);
    private final ButtonGroup audioRouteGroup = new ButtonGroup();
    private final RadioAudioPlayer audioPlayer = new RadioAudioPlayer(this::handleAudioOutputFailure);
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final AtomicBoolean failed = new AtomicBoolean();
    private final AtomicBoolean hasFrame = new AtomicBoolean();
    private final AtomicInteger frameCount = new AtomicInteger();
    private final AtomicReference<byte[]> latestFrame = new AtomicReference<>();
    private final Object writeLock = new Object();
    private final String portName;
    private final long startedAt = System.currentTimeMillis();
    private volatile SerialPort port;
    private volatile long lastFrameAt;
    private volatile boolean pcAudioActive;
    private Timer refreshTimer;
    private Timer rateTimer;

    static void open(Window owner, String portName) {
        new ScreenMirrorWindow(owner, portName).show();
    }

    private ScreenMirrorWindow(Window owner, String portName) {
        this.portName = portName;
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        frame.setMinimumSize(new Dimension(800, 420));
        frame.setSize(940, 500);
        frame.setLocationRelativeTo(owner);

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        screenPanel.setBorder(BorderFactory.createLineBorder(java.awt.Color.GRAY));
        root.add(screenPanel, BorderLayout.CENTER);
        JPanel keypadContainer = new JPanel(new GridBagLayout());
        keypadContainer.setOpaque(false);
        keypadContainer.add(createKeypadPanel());
        root.add(keypadContainer, BorderLayout.EAST);

        JPanel footer = new JPanel(new BorderLayout(8, 6));
        firmwareNote.setBorder(BorderFactory.createEmptyBorder(2, 0, 4, 0));
        footer.add(firmwareNote, BorderLayout.NORTH);
        JPanel controls = new JPanel(new BorderLayout(8, 0));
        controls.add(statusLabel, BorderLayout.CENTER);
        saveButton.setEnabled(false);
        saveButton.addActionListener(event -> saveScreenshot());
        controls.add(saveButton, BorderLayout.EAST);
        footer.add(controls, BorderLayout.SOUTH);
        root.add(footer, BorderLayout.SOUTH);
        frame.setContentPane(root);

        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                stop();
            }
        });
        UiText.install(frame);
    }

    private JPanel createKeypadPanel() {
        JPanel keypad = new KeypadCard();
        keypad.setPreferredSize(new Dimension(312, 310));
        keypad.setBorder(BorderFactory.createEmptyBorder(11, 12, 12, 12));
        keypad.setLayout(new BorderLayout(0, 7));

        JPanel header = new JPanel(new BorderLayout(0, 7));
        header.setOpaque(false);
        JPanel tabs = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        tabs.setOpaque(false);
        tabs.add(new ModelTab("UV-K1", false));
        tabs.add(new ModelTab("UV-K5", true));
        tabs.add(new JLabel("●●"));
        header.add(tabs, BorderLayout.CENTER);
        JSeparator separator = new JSeparator();
        separator.setForeground(new Color(165, 169, 175));
        header.add(separator, BorderLayout.SOUTH);
        keypad.add(header, BorderLayout.NORTH);

        JPanel keys = new JPanel(new GridLayout(4, 5, 6, 6));
        keys.setOpaque(false);
        addPttKey(keys);
        addKey(keys, "MENU", "", 0x0A, new Color(15, 136, 81),
                new Color(231, 255, 241), new Color(207, 247, 224),
                new Color(105, 217, 153));
        addKey(keys, "▲", "", 0x0B, new Color(38, 48, 62),
                new Color(250, 251, 253), new Color(224, 228, 234),
                new Color(155, 164, 176));
        addKey(keys, "▼", "", 0x0C, new Color(38, 48, 62),
                new Color(250, 251, 253), new Color(224, 228, 234),
                new Color(155, 164, 176));
        addKey(keys, "EXIT", "", 0x0D, new Color(199, 75, 0),
                new Color(255, 246, 235), new Color(255, 227, 204),
                new Color(255, 178, 103));

        addKey(keys, "F1", "SIDE1", 0x12, new Color(33, 99, 230),
                new Color(237, 247, 255), new Color(216, 236, 255),
                new Color(120, 183, 255));
        addKey(keys, "1", "Band ..7", 0x01);
        addKey(keys, "2", "A/B abc", 0x02);
        addKey(keys, "3", "V/M def", 0x03);
        addKey(keys, "*", "Scan", 0x0E);

        addKey(keys, "F2", "SIDE2", 0x11, new Color(33, 99, 230),
                new Color(237, 247, 255), new Color(216, 236, 255),
                new Color(120, 183, 255));
        addKey(keys, "4", "FC ghi", 0x04);
        addKey(keys, "5", "WX jkl", 0x05);
        addKey(keys, "6", "H/L mno", 0x06);
        addKey(keys, "0", "FM", 0x00);

        JPanel emptyKey = new JPanel();
        emptyKey.setOpaque(false);
        keys.add(emptyKey);
        addKey(keys, "7", "VOX pqrs", 0x07);
        addKey(keys, "8", "R tuv", 0x08);
        addKey(keys, "9", "Call wxyz", 0x09);
        addKey(keys, "#", "↑ F", 0x0F);
        keypad.add(keys, BorderLayout.CENTER);

        audioRouteGroup.add(radioSoundButton);
        audioRouteGroup.add(pcAudioButton);
        radioSoundButton.setSelected(true);
        radioSoundButton.setEnabled(false);
        pcAudioButton.setEnabled(false);
        radioSoundButton.setToolTipText("Play radio audio through the radio speaker.");
        pcAudioButton.setToolTipText("Stream radio audio over USB and play it on this computer.");
        radioSoundButton.addActionListener(event -> selectAudioRoute(false));
        pcAudioButton.addActionListener(event -> selectAudioRoute(true));
        JPanel audioRoutes = new JPanel(new GridLayout(1, 2, 6, 0));
        audioRoutes.setOpaque(false);
        audioRoutes.add(radioSoundButton);
        audioRoutes.add(pcAudioButton);
        keypad.add(audioRoutes, BorderLayout.SOUTH);
        return keypad;
    }

    private void addKey(JPanel keys, String label, String subtitle, int keyCode) {
        addKey(keys, label, subtitle, keyCode, new Color(47, 57, 72),
                new Color(250, 251, 253), new Color(224, 228, 234),
                new Color(155, 164, 176));
    }

    private void addPttKey(JPanel keys) {
        KeypadButton button = new KeypadButton("PTT", "TEST", new Color(255, 92, 111),
                new Color(255, 224, 227), new Color(255, 198, 202),
                new Color(255, 99, 112));
        button.setEnabled(false);
        button.setToolTipText("Experimental: sends one short PTT command on click. " +
                "CECHWN ignores it; other firmware may transmit without automatic release.");
        button.getAccessibleContext().setAccessibleName(UiText.text("Experimental PTT test"));
        installPttHandler(button);
        keyButtons.add(button);
        keys.add(button);
    }

    private void addKey(JPanel keys, String label, String subtitle, int keyCode,
                        Color textColor, Color topColor, Color bottomColor, Color borderColor) {
        KeypadButton button = new KeypadButton(label, subtitle, textColor,
                topColor, bottomColor, borderColor);
        button.setEnabled(false);
        button.setToolTipText("Click for a short press; hold for a long press. " +
                "Requires compatible K5Viewer firmware.");
        installKeyHandler(button, keyCode);
        keyButtons.add(button);
        keys.add(button);
    }

    private void installKeyHandler(JButton button, int keyCode) {
        boolean[] longPressSent = {false};
        Timer longPressTimer = new Timer(500, event -> {
            if (button.isEnabled() && running.get()) {
                longPressSent[0] = true;
                sendKey(keyCode, true);
            }
        });
        longPressTimer.setRepeats(false);

        button.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                if (!button.isEnabled() || !running.get()) {
                    return;
                }
                longPressSent[0] = false;
                longPressTimer.restart();
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                if (longPressTimer.isRunning()) {
                    longPressTimer.stop();
                }
                if (button.isEnabled() && running.get() && !longPressSent[0]) {
                    sendKey(keyCode, false);
                }
                longPressSent[0] = false;
            }
        });
    }

    private void installPttHandler(JButton button) {
        button.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                if (button.isEnabled() && running.get()) {
                    if (sendKey(0x10, false)) {
                        setStatus("PTT test command sent; radio acceptance is not confirmed.");
                    }
                }
            }
        });
    }

    static byte[] buildKeyPacket(int keyCode, boolean longPress) {
        if (keyCode < 0 || keyCode > 0x12 || (keyCode == 0x10 && longPress)) {
            throw new IllegalArgumentException("Unsupported remote key code.");
        }
        return new byte[]{(byte) 0xAA, 0x55, (byte) (longPress ? 0x04 : 0x03), (byte) keyCode};
    }

    private void show() {
        frame.setVisible(true);
        refreshTimer = new Timer(33, event -> refreshDisplay());
        refreshTimer.start();
        rateTimer = new Timer(1000, event -> updateRate());
        rateTimer.start();
        Thread reader = new Thread(this::readScreen, "quansheng-screen-mirror");
        reader.setDaemon(true);
        reader.start();
    }

    private void readScreen() {
        ScreenMirrorProtocol decoder = new ScreenMirrorProtocol(audioPlayer::accept);
        long lastKeepalive = 0;
        try {
            port = SerialDfuFlasher.openPort(portName);
            port.setDTR();
            port.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 20, 1000);
            setControlsEnabled(true);
            setStatus("Connected to " + portName + "; waiting for screen data…");
            if (!sendAudioRoute(false)) {
                throw new IOException("Could not select radio-speaker audio output.");
            }
            byte[] incoming = new byte[READ_BUFFER_SIZE];

            while (running.get()) {
                long now = System.currentTimeMillis();
                if (now - lastKeepalive >= KEEPALIVE_INTERVAL_MS) {
                    synchronized (writeLock) {
                        if (port.writeBytes(KEEPALIVE, KEEPALIVE.length) != KEEPALIVE.length) {
                            throw new IOException("Could not send the screen-stream keepalive.");
                        }
                    }
                    lastKeepalive = now;
                }

                int available = port.bytesAvailable();
                int requested = available > 0 ? Math.min(available, incoming.length) : 1;
                int count = port.readBytes(incoming, requested);
                if (count < 0) {
                    if (running.get()) {
                        throw new IOException("Serial read failed on " + portName + ".");
                    }
                    break;
                }
                if (count > 0) {
                    List<byte[]> frames = decoder.accept(incoming, count);
                    if (!frames.isEmpty()) {
                        latestFrame.set(frames.get(frames.size() - 1));
                        frameCount.addAndGet(frames.size());
                        lastFrameAt = System.currentTimeMillis();
                    }
                }
            }
        } catch (IOException failure) {
            if (running.get()) {
                failed.set(true);
                setStatus("Screen mirror failed: " + failure.getMessage());
            }
        } finally {
            running.set(false);
            setControlsEnabled(false);
            closeRadioConnection();
        }
    }

    private void refreshDisplay() {
        byte[] image = latestFrame.getAndSet(null);
        if (image != null) {
            screenPanel.setFrame(image);
            hasFrame.set(true);
            saveButton.setEnabled(true);
            statusLabel.setText("Live screen from " + portName);
            frame.repaint();
        }
        long lastUpdate = lastFrameAt == 0 ? startedAt : lastFrameAt;
        if (!hasFrame.get() && !failed.get() &&
                System.currentTimeMillis() - lastUpdate > 5_000) {
            statusLabel.setText("No screen data yet. Check the cable and firmware feature noted below.");
        }
    }

    private void updateRate() {
        int frames = frameCount.getAndSet(0);
        if (hasFrame.get()) {
            frame.setTitle(String.format("Quansheng Screen Mirror — %d FPS", frames));
        } else if (failed.get()) {
            frame.setTitle("Quansheng Screen Mirror — Connection error");
        } else {
            frame.setTitle("Quansheng Screen Mirror — Waiting");
        }
    }

    private void saveScreenshot() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(UiText.text("Save radio screen as PNG"));
        chooser.setFileFilter(new FileNameExtensionFilter(UiText.text("PNG images (*.png)"), "png"));
        chooser.setSelectedFile(Path.of("quansheng-screen.png").toFile());
        if (chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        try {
            if (!ImageIO.write(screenPanel.imageCopy(), "png", chooser.getSelectedFile())) {
                throw new IOException("PNG image writer is unavailable.");
            }
            statusLabel.setText("Screenshot saved.");
        } catch (IOException failure) {
            statusLabel.setText("Could not save screenshot: " + failure.getMessage());
        }
    }

    private void setStatus(String message) {
        SwingUtilities.invokeLater(() -> {
            if (frame.isDisplayable()) {
                statusLabel.setText(message);
            }
        });
    }

    private boolean sendKey(int keyCode, boolean longPress) {
        SerialPort openPort = port;
        if (!running.get() || openPort == null || !openPort.isOpen()) {
            return false;
        }
        byte[] packet = buildKeyPacket(keyCode, longPress);
        try {
            synchronized (writeLock) {
                if (!running.get() || !openPort.isOpen()) {
                    return false;
                }
                if (openPort.writeBytes(packet, packet.length) != packet.length) {
                    throw new IOException("Could not send the keypad command.");
                }
            }
            return true;
        } catch (IOException failure) {
            failed.set(true);
            setStatus("Key control failed: " + failure.getMessage());
            return false;
        }
    }

    static byte[] buildAudioRoutePacket(boolean computer) {
        int config = computer ? 0x40 : 0x20;
        int checksum = (0x17 + 1 + config) & 0xff;
        return new byte[]{(byte) 0xab, (byte) 0xcd, 0x17, 0x01, (byte) config, (byte) checksum};
    }

    private void selectAudioRoute(boolean computer) {
        if (computer == pcAudioActive) {
            return;
        }
        if (!running.get() || port == null || !port.isOpen()) {
            setAudioRouteSelection(pcAudioActive);
            return;
        }

        if (computer) {
            try {
                audioPlayer.start();
            } catch (LineUnavailableException | IllegalArgumentException failure) {
                setAudioRouteSelection(false);
                setStatus("Could not start PC audio: " + failure.getMessage());
                return;
            }
            pcAudioActive = true;
            if (!sendAudioRoute(true)) {
                pcAudioActive = false;
                audioPlayer.stop();
                setAudioRouteSelection(false);
                return;
            }
            setAudioRouteSelection(true);
            setStatus("PC audio selected; waiting for audio from compatible firmware.");
            return;
        }

        if (!sendAudioRoute(false)) {
            setAudioRouteSelection(true);
            return;
        }
        pcAudioActive = false;
        audioPlayer.stop();
        setAudioRouteSelection(false);
        setStatus("Radio speaker audio selected.");
    }

    private boolean sendAudioRoute(boolean computer) {
        SerialPort openPort = port;
        if (!running.get() || openPort == null || !openPort.isOpen()) {
            return false;
        }
        byte[] packet = buildAudioRoutePacket(computer);
        try {
            synchronized (writeLock) {
                if (!running.get() || !openPort.isOpen()) {
                    return false;
                }
                if (openPort.writeBytes(packet, packet.length) != packet.length) {
                    throw new IOException("Could not send the audio-routing command.");
                }
            }
            return true;
        } catch (IOException failure) {
            setStatus("Audio routing failed: " + failure.getMessage());
            return false;
        }
    }

    private void setAudioRouteSelection(boolean computer) {
        radioSoundButton.setSelected(!computer);
        pcAudioButton.setSelected(computer);
    }

    private void setControlsEnabled(boolean enabled) {
        SwingUtilities.invokeLater(() -> {
            keyButtons.forEach(button -> button.setEnabled(enabled));
            radioSoundButton.setEnabled(enabled);
            pcAudioButton.setEnabled(enabled);
        });
    }

    private void handleAudioOutputFailure(String message) {
        SwingUtilities.invokeLater(() -> {
            pcAudioActive = false;
            audioPlayer.stop();
            setAudioRouteSelection(false);
            if (running.get() && sendAudioRoute(false)) {
                setStatus(message + " Radio speaker audio restored.");
            } else {
                setStatus(message);
            }
        });
    }

    private void closeRadioConnection() {
        audioPlayer.stop();
        synchronized (writeLock) {
            SerialPort openPort = port;
            if (openPort != null && openPort.isOpen()) {
                if (pcAudioActive) {
                    byte[] packet = buildAudioRoutePacket(false);
                    if (openPort.writeBytes(packet, packet.length) != packet.length) {
                        setStatus("Could not restore radio-speaker audio before closing.");
                    }
                }
                openPort.closePort();
            }
        }
        pcAudioActive = false;
        SwingUtilities.invokeLater(() -> setAudioRouteSelection(false));
    }

    private void stop() {
        running.set(false);
        setControlsEnabled(false);
        if (refreshTimer != null) {
            refreshTimer.stop();
        }
        if (rateTimer != null) {
            rateTimer.stop();
        }
        closeRadioConnection();
    }

    private static final class AudioRouteButton extends JToggleButton {
        private final boolean radioRoute;

        private AudioRouteButton(String label, boolean selected) {
            super(label);
            radioRoute = "Radio sound".equals(label);
            setSelected(selected);
            setEnabled(false);
            setFocusable(false);
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setPreferredSize(new Dimension(100, 32));
            getAccessibleContext().setAccessibleName(label);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int width = getWidth() - 3;
            int height = getHeight() - 4;
            g.setColor(new Color(78, 87, 98, 50));
            g.fillRoundRect(2, 3, width, height, 9, 9);
            Color top = new Color(250, 251, 253);
            Color bottom = new Color(224, 228, 234);
            Color border = new Color(155, 164, 176);
            Color text = new Color(47, 57, 72);
            if (isSelected()) {
                if (radioRoute) {
                    top = new Color(255, 242, 222);
                    bottom = new Color(255, 218, 174);
                    border = new Color(238, 157, 69);
                    text = new Color(154, 77, 12);
                } else {
                    top = new Color(72, 131, 247);
                    bottom = new Color(39, 101, 225);
                    border = new Color(31, 87, 211);
                    text = Color.WHITE;
                }
            }
            g.setPaint(new GradientPaint(0, 1, top, 0, getHeight(), bottom));
            g.fillRoundRect(1, 1, width, height, 9, 9);
            g.setColor(border);
            g.drawRoundRect(1, 1, width, height, 9, 9);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
            g.setColor(text);
            FontMetrics metrics = g.getFontMetrics();
            g.drawString(getText(), (getWidth() - metrics.stringWidth(getText())) / 2,
                    (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
            g.dispose();
        }
    }

    private static final class KeypadCard extends JPanel {
        private KeypadCard() {
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int width = getWidth() - 3;
            int height = getHeight() - 4;
            g.setColor(new Color(90, 99, 110, 65));
            g.fillRoundRect(2, 3, width, height, 24, 24);
            g.setPaint(new GradientPaint(0, 0, new Color(236, 238, 241),
                    0, getHeight(), new Color(202, 207, 213)));
            g.fillRoundRect(1, 1, width, height, 23, 23);
            g.setColor(new Color(147, 154, 162));
            g.drawRoundRect(1, 1, width, height, 23, 23);
            g.setColor(new Color(255, 255, 255, 110));
            g.drawRoundRect(2, 2, width - 2, height - 2, 21, 21);
            for (int x = 7; x < getWidth() - 7; x += 4) {
                g.setColor(new Color(255, 255, 255, 18));
                g.drawLine(x, 5, x, getHeight() - 7);
            }
            g.dispose();
        }
    }

    private static final class ModelTab extends JButton {
        private final boolean selected;

        private ModelTab(String label, boolean selected) {
            super(label);
            this.selected = selected;
            setEnabled(false);
            setFocusable(false);
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setPreferredSize(new Dimension(56, 24));
            getAccessibleContext().setAccessibleName(label);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color fill = selected ? new Color(39, 101, 239) : new Color(239, 241, 245);
            g.setColor(fill);
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
            g.setColor(selected ? new Color(31, 87, 211) : new Color(161, 168, 177));
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
            g.setFont(new Font(Font.MONOSPACED, selected ? Font.BOLD : Font.PLAIN, 9));
            g.setColor(selected ? Color.WHITE : new Color(66, 75, 88));
            FontMetrics metrics = g.getFontMetrics();
            g.drawString(getText(), (getWidth() - metrics.stringWidth(getText())) / 2,
                    (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
            g.dispose();
        }
    }

    private static final class KeypadButton extends JButton {
        private final String label;
        private final String subtitle;
        private final Color textColor;
        private final Color topColor;
        private final Color bottomColor;
        private final Color borderColor;

        private KeypadButton(String label, String subtitle, Color textColor,
                             Color topColor, Color bottomColor, Color borderColor) {
            super(label);
            this.label = label;
            this.subtitle = subtitle;
            this.textColor = textColor;
            this.topColor = topColor;
            this.bottomColor = bottomColor;
            this.borderColor = borderColor;
            setFocusable(false);
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setRolloverEnabled(true);
            setMargin(new Insets(0, 0, 0, 0));
            setPreferredSize(new Dimension(52, 44));
            getAccessibleContext().setAccessibleName(
                    subtitle.isEmpty() ? label : label + ", " + subtitle);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int width = getWidth() - 3;
            int height = getHeight() - 4;
            g.setColor(new Color(78, 87, 98, 55));
            g.fillRoundRect(2, 3, width, height, 9, 9);
            Color upper = topColor;
            Color lower = bottomColor;
            if (getModel().isPressed()) {
                upper = bottomColor;
                lower = topColor;
            }
            g.setPaint(new GradientPaint(0, 1, upper, 0, getHeight(), lower));
            g.fillRoundRect(1, 1, width, height, 9, 9);
            g.setColor(borderColor);
            g.drawRoundRect(1, 1, width, height, 9, 9);
            g.setColor(new Color(255, 255, 255, 150));
            g.drawLine(7, 3, width - 5, 3);

            int mainSize = label.length() > 3 ? 10 : 14;
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, mainSize));
            FontMetrics mainMetrics = g.getFontMetrics();
            g.setColor(textColor);
            if (subtitle.isEmpty()) {
                int baseline = (getHeight() - mainMetrics.getHeight()) / 2 + mainMetrics.getAscent();
                g.drawString(label, (getWidth() - mainMetrics.stringWidth(label)) / 2, baseline);
            } else {
                Font subFont = new Font(Font.SANS_SERIF, Font.PLAIN, 8);
                FontMetrics subMetrics = g.getFontMetrics(subFont);
                int groupHeight = mainMetrics.getHeight() + subMetrics.getHeight() - 1;
                int mainBaseline = (getHeight() - groupHeight) / 2 + mainMetrics.getAscent();
                g.drawString(label, (getWidth() - mainMetrics.stringWidth(label)) / 2, mainBaseline);
                g.setFont(subFont);
                g.setColor(new Color(textColor.getRed(), textColor.getGreen(), textColor.getBlue(), 155));
                g.drawString(subtitle, (getWidth() - subMetrics.stringWidth(subtitle)) / 2,
                        mainBaseline + subMetrics.getAscent() + 1);
            }
            g.dispose();
        }
    }

    private static final class ScreenPanel extends JPanel {
        private static final int LCD_BACKGROUND = 0xfff2a341;
        private static final int LCD_PIXEL = 0xff291407;
        private BufferedImage image = new BufferedImage(
                ScreenMirrorProtocol.WIDTH, ScreenMirrorProtocol.HEIGHT, BufferedImage.TYPE_INT_RGB);

        private ScreenPanel() {
            setPreferredSize(new Dimension(640, 320));
            setBackground(new java.awt.Color(LCD_BACKGROUND));
            int[] blank = new int[ScreenMirrorProtocol.WIDTH * ScreenMirrorProtocol.HEIGHT];
            Arrays.fill(blank, LCD_BACKGROUND);
            image.setRGB(0, 0, ScreenMirrorProtocol.WIDTH, ScreenMirrorProtocol.HEIGHT,
                    blank, 0, ScreenMirrorProtocol.WIDTH);
        }

        private void setFrame(byte[] framebuffer) {
            int[] pixels = new int[ScreenMirrorProtocol.WIDTH * ScreenMirrorProtocol.HEIGHT];
            for (int pixel = 0; pixel < pixels.length; pixel++) {
                int set = (framebuffer[pixel >>> 3] >>> (pixel & 7)) & 1;
                pixels[pixel] = set == 1 ? LCD_PIXEL : LCD_BACKGROUND;
            }
            image.setRGB(0, 0, ScreenMirrorProtocol.WIDTH, ScreenMirrorProtocol.HEIGHT,
                    pixels, 0, ScreenMirrorProtocol.WIDTH);
            repaint();
        }

        private BufferedImage imageCopy() {
            BufferedImage copy = new BufferedImage(
                    ScreenMirrorProtocol.WIDTH, ScreenMirrorProtocol.HEIGHT, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = copy.createGraphics();
            graphics.drawImage(image, 0, 0, null);
            graphics.dispose();
            return copy;
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            int scale = Math.max(1, Math.min(getWidth() / ScreenMirrorProtocol.WIDTH,
                    getHeight() / ScreenMirrorProtocol.HEIGHT));
            int width = ScreenMirrorProtocol.WIDTH * scale;
            int height = ScreenMirrorProtocol.HEIGHT * scale;
            int x = (getWidth() - width) / 2;
            int y = (getHeight() - height) / 2;
            g.drawImage(image, x, y, width, height, null);
            g.dispose();
        }
    }
}
