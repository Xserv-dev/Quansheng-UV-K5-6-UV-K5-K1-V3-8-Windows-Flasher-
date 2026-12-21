package com.quansheng.flasher;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutionException;

public final class FlashToolApp {
    private static final String AUTO_DETECT = "Auto-detect";
    private static final String MODEL_LEGACY = "UV-K5 V1/V2 (legacy)";
    private static final String MODEL_K5_V3 = "UV-K5 V3 / UV-K1(8) V3";
    private static final String MODEL_K1 = "UV-K1 (standard)";
    private final JFrame frame = new JFrame("Quansheng Firmware Flasher");
    private final JComboBox<String> modelBox = new JComboBox<>(
            new String[]{AUTO_DETECT, MODEL_LEGACY, MODEL_K5_V3, MODEL_K1});
    private final JComboBox<SerialDfuFlasher.PortChoice> portBox = new JComboBox<>();
    private final JTextField fileField = new JTextField();
    private final JTextField urlField = new JTextField();
    private final JComboBox<FirmwarePresets.Preset> presetBox = new JComboBox<>();
    private final JComboBox<FirmwarePresets.Asset> presetAssetBox = new JComboBox<>();
    private final JCheckBox safetyCheck = new JCheckBox(
            "I have confirmed this firmware is intended for the detected radio model.");
    private final JButton refreshButton = new JButton("Refresh");
    private final JButton detectButton = new JButton("Detect bootloader");
    private final JButton screenMirrorButton = new JButton("Screen mirror");
    private final JButton browseButton = new JButton("Browse…");
    private final JButton bundledFirmwareButton = new JButton("Load bundled F4HWN");
    private final JButton downloadButton = new JButton("Download…");
    private final JButton refreshPresetsButton = new JButton("Find releases");
    private final JButton downloadPresetButton = new JButton("Download preset");
    private final JButton flashButton = new JButton("Flash firmware");
    private final JLabel detectedLabel = new JLabel("Detected radio: not checked");
    private final JLabel firmwareInfoLabel = new JLabel("Choose a firmware file or download one from an HTTPS URL.");
    private final JLabel presetNoteLabel = new JLabel("Choose a project to browse its latest GitHub release assets.");
    private final JLabel statusLabel = new JLabel("Ready.");
    private final JProgressBar progressBar = new JProgressBar(0, 100);

    private FirmwareImage firmware;
    private boolean bundledFirmwareSelected;
    private String detectedBootVersion;
    private String detectedPort;
    private boolean busy;
    private boolean refreshingPorts;

    private FlashToolApp() {
        createWindow();
        refreshPorts();
        updateFlashButton();
        updatePresetDownloadButton();
    }

    public static void main(String[] args) {
        if (args.length > 0 && "--self-test".equals(args[0])) {
            try {
                SelfTest.run();
                System.out.println("All Java flasher self-tests passed.");
            } catch (Exception failure) {
                System.err.println("Java flasher self-test failed: " + failure.getMessage());
                System.exit(1);
            }
            return;
        }
        if (args.length > 0 && "--preset-online-test".equals(args[0])) {
            try {
                for (FirmwarePresets.Preset preset : FirmwarePresets.all()) {
                    List<FirmwarePresets.Asset> assets = FirmwarePresets.loadLatestAssets(preset);
                    System.out.println(preset.name() + ": " + assets.size() + " firmware asset(s), latest " +
                            assets.get(0));
                }
            } catch (Exception failure) {
                System.err.println("Preset online test failed: " + failure.getMessage());
                System.exit(1);
            }
            return;
        }
        UiText.initialize();
        if (args.length > 0 && "--ui-smoke-test".equals(args[0])) {
            SwingUtilities.invokeLater(() -> {
                FlashToolApp app = new FlashToolApp();
                Timer timer = new Timer(300, event -> app.frame.dispose());
                timer.setRepeats(false);
                timer.start();
                app.frame.setVisible(true);
            });
            return;
        }
        SwingUtilities.invokeLater(() -> {
            new FlashToolApp().frame.setVisible(true);
        });
    }

    private void createWindow() {
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.setMinimumSize(new Dimension(820, 690));
        frame.setSize(850, 730);
        frame.setLocationRelativeTo(null);

        JPanel root = new JPanel(new BorderLayout(12, 12));
        root.setBorder(BorderFactory.createEmptyBorder(18, 20, 16, 20));
        frame.setContentPane(root);

        JLabel title = new JLabel("QUANSHENG FIRMWARE FLASHER");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 19f));
        JPanel heading = new JPanel(new BorderLayout(8, 0));
        heading.add(title, BorderLayout.CENTER);
        JPanel languageControls = new JPanel(new BorderLayout(5, 0));
        languageControls.add(new JLabel("Language:"), BorderLayout.WEST);
        JComboBox<UiText.Language> languageBox = new JComboBox<>(UiText.languages());
        languageBox.setSelectedItem(UiText.currentLanguage());
        languageBox.setToolTipText("Choose interface language");
        languageBox.addActionListener(event ->
                UiText.setLanguage((UiText.Language) languageBox.getSelectedItem()));
        languageControls.add(languageBox, BorderLayout.CENTER);
        heading.add(languageControls, BorderLayout.EAST);
        root.add(heading, BorderLayout.NORTH);

        modelBox.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                return super.getListCellRendererComponent(list,
                        value == null ? null : UiText.text(value.toString()),
                        index, isSelected, cellHasFocus);
            }
        });

        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        root.add(content, BorderLayout.CENTER);

        JLabel warning = new JLabel("<html><b>Warning:</b> wrong firmware can permanently brick a radio. " +
                "Unknown bootloaders, model mismatches, and images outside supported size limits are blocked.</html>");
        warning.setOpaque(true);
        warning.setBackground(new Color(255, 242, 204));
        warning.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(218, 180, 90)),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        warning.setPreferredSize(new Dimension(740, 48));
        content.add(warning);
        content.add(Box.createVerticalStrut(10));

        content.add(createRadioPanel());
        content.add(Box.createVerticalStrut(10));
        content.add(createFirmwarePanel());
        content.add(Box.createVerticalStrut(8));

        safetyCheck.setAlignmentX(Component.LEFT_ALIGNMENT);
        safetyCheck.addActionListener(event -> updateFlashButton());
        content.add(safetyCheck);

        JTextArea help = new JTextArea("DFU mode: UV-K5 V1/V2: hold PTT while powering on. " +
                "UV-K5 V3 / UV-K1: hold PTT + Side Key 2 while powering on. Keep the radio powered until completion.");
        help.setEditable(false);
        help.setOpaque(false);
        help.setLineWrap(true);
        help.setWrapStyleWord(true);
        help.setFocusable(false);
        help.setBorder(BorderFactory.createEmptyBorder(8, 4, 8, 4));
        help.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.add(help);

        JPanel footer = new JPanel(new BorderLayout(10, 8));
        footer.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        progressBar.setStringPainted(true);
        footer.add(progressBar, BorderLayout.NORTH);
        JPanel bottom = new JPanel(new BorderLayout(10, 0));
        bottom.add(statusLabel, BorderLayout.CENTER);
        flashButton.setPreferredSize(new Dimension(135, 34));
        flashButton.setEnabled(false);
        flashButton.addActionListener(event -> startFlash());
        bottom.add(flashButton, BorderLayout.EAST);
        footer.add(bottom, BorderLayout.CENTER);
        root.add(footer, BorderLayout.SOUTH);

        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                if (busy) {
                    showMessage(
                            "Wait for the current operation to finish before closing the flasher.",
                            "Operation in progress", JOptionPane.WARNING_MESSAGE);
                } else {
                    frame.dispose();
                }
            }
        });
        UiText.install(frame);
    }

    private JPanel createRadioPanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createTitledBorder("Radio"));
        GridBagConstraints c = constraints();

        c.gridx = 0;
        c.gridy = 0;
        c.weightx = 0;
        panel.add(new JLabel("Model:"), c);
        c.gridx = 1;
        c.weightx = 1;
        modelBox.setSelectedItem(AUTO_DETECT);
        panel.add(modelBox, c);

        c.gridx = 2;
        c.weightx = 0;
        panel.add(new JLabel("COM port:"), c);
        c.gridx = 3;
        c.weightx = 1;
        panel.add(portBox, c);
        c.gridx = 4;
        c.weightx = 0;
        panel.add(refreshButton, c);

        c.gridx = 0;
        c.gridy = 1;
        c.gridwidth = 1;
        c.anchor = GridBagConstraints.WEST;
        screenMirrorButton.setToolTipText("Show the radio's live LCD over its serial connection.");
        screenMirrorButton.addActionListener(event -> openScreenMirror());
        panel.add(screenMirrorButton, c);
        c.gridx = 1;
        detectButton.addActionListener(event -> startDetection());
        panel.add(detectButton, c);
        c.gridx = 2;
        c.gridy = 1;
        c.gridwidth = 3;
        c.weightx = 1;
        panel.add(detectedLabel, c);

        refreshButton.addActionListener(event -> refreshPorts());
        modelBox.addActionListener(event -> {
            safetyCheck.setSelected(false);
            updateFlashButton();
            updatePresetDownloadButton();
        });
        portBox.addActionListener(event -> {
            if (!refreshingPorts) {
                safetyCheck.setSelected(false);
                updateFlashButton();
            }
        });
        return panel;
    }

    private JPanel createFirmwarePanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createTitledBorder("Firmware image"));
        GridBagConstraints c = constraints();

        c.gridx = 0;
        c.gridy = 0;
        c.weightx = 0;
        panel.add(new JLabel("Local .bin:"), c);
        c.gridx = 1;
        c.weightx = 1;
        fileField.setEditable(false);
        panel.add(fileField, c);
        c.gridx = 2;
        c.weightx = 0;
        browseButton.addActionListener(event -> browseFirmware());
        panel.add(browseButton, c);
        c.gridx = 3;
        bundledFirmwareButton.setToolTipText("Load the F4HWN v4.3 firmware bundled in this application.");
        bundledFirmwareButton.addActionListener(event -> loadBundledF4hwn());
        panel.add(bundledFirmwareButton, c);

        c.gridx = 0;
        c.gridy = 1;
        panel.add(new JLabel("Download URL:"), c);
        c.gridx = 1;
        c.weightx = 1;
        urlField.setToolTipText("Enter a direct HTTPS URL to a firmware .bin file.");
        panel.add(urlField, c);
        c.gridx = 2;
        c.weightx = 0;
        downloadButton.addActionListener(event -> startDownload());
        panel.add(downloadButton, c);

        c.gridx = 1;
        c.gridy = 2;
        c.gridwidth = 2;
        c.weightx = 1;
        firmwareInfoLabel.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        panel.add(firmwareInfoLabel, c);

        c.gridx = 0;
        c.gridy = 3;
        c.gridwidth = 1;
        c.weightx = 0;
        panel.add(new JLabel("Preset:"), c);
        c.gridx = 1;
        c.weightx = 1;
        panel.add(presetBox, c);
        c.gridx = 2;
        c.weightx = 1;
        panel.add(presetAssetBox, c);
        c.gridx = 3;
        c.weightx = 0;
        panel.add(refreshPresetsButton, c);

        c.gridx = 0;
        c.gridy = 4;
        c.gridwidth = 3;
        c.weightx = 1;
        panel.add(presetNoteLabel, c);
        c.gridx = 3;
        c.gridwidth = 1;
        c.weightx = 0;
        panel.add(downloadPresetButton, c);

        for (FirmwarePresets.Preset preset : FirmwarePresets.all()) {
            presetBox.addItem(preset);
        }
        presetBox.setSelectedIndex(-1);
        refreshPresetsButton.addActionListener(event -> loadPresetAssets());
        presetBox.addActionListener(event -> presetChanged());
        presetAssetBox.addActionListener(event -> {
            safetyCheck.setSelected(false);
            updatePresetDownloadButton();
        });
        downloadPresetButton.addActionListener(event -> startPresetDownload());
        return panel;
    }

    private static GridBagConstraints constraints() {
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(6, 8, 6, 8);
        c.fill = GridBagConstraints.HORIZONTAL;
        c.anchor = GridBagConstraints.WEST;
        return c;
    }

    private void refreshPorts() {
        String oldSelection = selectedPortName();
        refreshingPorts = true;
        portBox.removeAllItems();
        List<SerialDfuFlasher.PortChoice> ports = SerialDfuFlasher.listPorts();
        for (SerialDfuFlasher.PortChoice port : ports) {
            portBox.addItem(port);
            if (port.name().equals(oldSelection)) {
                portBox.setSelectedItem(port);
            }
        }
        if (portBox.getSelectedIndex() < 0 && portBox.getItemCount() > 0) {
            portBox.setSelectedIndex(0);
        }
        refreshingPorts = false;
        updateFlashButton();
    }

    private void browseFirmware() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(UiText.text("Select firmware image"));
        chooser.setFileFilter(new FileNameExtensionFilter(UiText.text("Firmware images (*.bin)"), "bin"));
        if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) {
            loadFirmware(chooser.getSelectedFile().toPath());
        }
    }

    private void loadFirmware(Path path) {
        safetyCheck.setSelected(false);
        bundledFirmwareSelected = false;
        try {
            firmware = FirmwareImage.read(path);
            fileField.setText(path.toString());
            firmwareInfoLabel.setText(firmware.hasAssetPack()
                    ? String.format("%s | %,d-byte image + %,d-byte assets (%,d total) | %s",
                            firmware.format(), firmware.image().length, firmware.assetPack().length,
                            firmware.fileSize(), firmware.version())
                    : String.format("%s | %,d bytes | %s",
                            firmware.format(), firmware.image().length, firmware.version()));
            statusLabel.setText("Firmware loaded. Detect the radio before flashing.");
            progressBar.setValue(0);
        } catch (IOException failure) {
            firmware = null;
            fileField.setText(path.toString());
            firmwareInfoLabel.setText("Invalid or unsupported firmware image.");
            statusLabel.setText(failure.getMessage());
            showMessage(failure.getMessage(),
                    "Firmware file rejected", JOptionPane.ERROR_MESSAGE);
        }
        updateFlashButton();
    }

    private void loadBundledF4hwn() {
        safetyCheck.setSelected(false);
        try {
            firmware = FirmwareImage.readBundledF4hwn();
            bundledFirmwareSelected = true;
            fileField.setText("Bundled F4HWN Custom v4.3");
            firmwareInfoLabel.setText(String.format("%s | %,d bytes | UV-K5 V1/V2 only",
                    firmware.format(), firmware.image().length));
            statusLabel.setText("Bundled F4HWN firmware loaded. Detect the radio before flashing.");
            progressBar.setValue(0);
        } catch (IOException failure) {
            firmware = null;
            bundledFirmwareSelected = false;
            firmwareInfoLabel.setText("Bundled F4HWN firmware is unavailable.");
            statusLabel.setText(failure.getMessage());
            showMessage(failure.getMessage(),
                    "Bundled firmware unavailable", JOptionPane.ERROR_MESSAGE);
        }
        updateFlashButton();
    }

    private void startDownload() {
        URI uri;
        try {
            uri = URI.create(urlField.getText().trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
                throw new IllegalArgumentException("Only direct HTTPS firmware URLs are allowed.");
            }
        } catch (IllegalArgumentException failure) {
            showMessage(failure.getMessage(), "Invalid URL", JOptionPane.ERROR_MESSAGE);
            return;
        }

        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(UiText.text("Save firmware download"));
        chooser.setFileFilter(new FileNameExtensionFilter(UiText.text("Firmware images (*.bin)"), "bin"));
        String filename = Path.of(uri.getPath()).getFileName() == null
                ? "firmware.bin" : Path.of(uri.getPath()).getFileName().toString();
        chooser.setSelectedFile(Path.of(filename).toFile());
        if (chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) {
            return;
        }

        clearFirmware();
        downloadFile(uri, chooser.getSelectedFile().toPath().toAbsolutePath().normalize(),
                0, "", false, null);
    }

    private void presetChanged() {
        FirmwarePresets.Preset preset = selectedPreset();
        presetAssetBox.removeAllItems();
        clearFirmware();
        if (preset == null) {
            presetNoteLabel.setText("Choose a project to browse its latest GitHub release assets.");
        } else {
            presetNoteLabel.setText(preset.note());
        }
        updatePresetDownloadButton();
    }

    private void loadPresetAssets() {
        FirmwarePresets.Preset preset = selectedPreset();
        if (preset == null) {
            showMessage("Select a firmware project first.");
            return;
        }
        DfuProtocol.Target target = currentRadioTarget();
        if (target != null && !preset.supports(target)) {
            presetAssetBox.removeAllItems();
            presetNoteLabel.setText("This project is not intended for the selected radio family.");
            updatePresetDownloadButton();
            return;
        }

        presetAssetBox.removeAllItems();
        setBusy(true);
        statusLabel.setText("Looking up " + preset.name() + " releases on GitHub…");
        new SwingWorker<List<FirmwarePresets.Asset>, Void>() {
            @Override
            protected List<FirmwarePresets.Asset> doInBackground() throws Exception {
                return FirmwarePresets.loadLatestAssets(preset);
            }

            @Override
            protected void done() {
                setBusy(false);
                try {
                    for (FirmwarePresets.Asset asset : get()) {
                        presetAssetBox.addItem(asset);
                    }
                    if (presetAssetBox.getItemCount() > 0) {
                        presetAssetBox.setSelectedIndex(0);
                    }
                    presetNoteLabel.setText(preset.note() + " Select a release asset.");
                    statusLabel.setText("Release assets loaded from " + preset.repository() + ".");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    showPresetError("Release lookup was interrupted.");
                } catch (ExecutionException failure) {
                    showPresetError(rootMessage(failure));
                }
                updatePresetDownloadButton();
            }
        }.execute();
    }

    private void startPresetDownload() {
        FirmwarePresets.Asset asset = (FirmwarePresets.Asset) presetAssetBox.getSelectedItem();
        DfuProtocol.Target target = currentRadioTarget();
        if (asset == null || target == null) {
            showMessage(
                    "Select a radio model or detect the radio before downloading a firmware preset.");
            return;
        }
        if (!asset.preset().supports(target)) {
            showMessage("This firmware preset is not for the selected radio family.",
                    "Model mismatch", JOptionPane.ERROR_MESSAGE);
            return;
        }
        if (asset.preset().requiresExternalFlasher()) {
            int choice = showConfirm(
                    asset.preset().note() + "\n\nThis package will only be downloaded; it will not be sent " +
                            "to the radio by this flasher. Continue?",
                    "External flashing tool required", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            if (choice != JOptionPane.OK_OPTION) {
                return;
            }
        }

        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(UiText.text("Save firmware download"));
        chooser.setFileFilter(new FileNameExtensionFilter(UiText.text("Firmware package (*.bin)"), "bin"));
        chooser.setSelectedFile(Path.of(asset.name()).toFile());
        if (chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) {
            return;
        }

        clearFirmware();
        downloadFile(asset.downloadUri(), chooser.getSelectedFile().toPath().toAbsolutePath().normalize(),
                asset.size(), asset.digest(), asset.preset().requiresExternalFlasher(), asset.preset());
    }

    private void downloadFile(URI uri, Path destination, long expectedSize, String expectedDigest,
                             boolean packageOnly, FirmwarePresets.Preset preset) {
        safetyCheck.setSelected(false);
        setBusy(true);
        progressBar.setValue(0);
        statusLabel.setText("Connecting to HTTPS server…");

        SwingWorker<Path, String> worker = new SwingWorker<>() {
            @Override
            protected Path doInBackground() throws Exception {
                return FirmwareDownloads.download(uri, destination, expectedSize, expectedDigest,
                        (percentage, message) -> {
                            setProgress(percentage);
                            publish(message);
                        });
            }

            @Override
            protected void process(List<String> messages) {
                if (!messages.isEmpty()) {
                    statusLabel.setText(messages.get(messages.size() - 1));
                }
            }

            @Override
            protected void done() {
                setBusy(false);
                try {
                    Path downloaded = get();
                    if (packageOnly) {
                        clearFirmware();
                        fileField.setText(downloaded.toString());
                        firmwareInfoLabel.setText("Downloaded external-tool package; not loaded for direct flashing.");
                        presetNoteLabel.setText(preset.note());
                        statusLabel.setText("Package downloaded. Install it with the firmware project's recommended tool.");
                        return;
                    }
                    loadFirmware(downloaded);
                    if (firmware == null) {
                        return;
                    }
                    DfuProtocol.Target target = currentRadioTarget();
                    if (target != null) {
                        firmware.assertFitsTarget(target);
                    }
                    statusLabel.setText("Download complete; firmware image validated.");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    showDownloadError("Download was interrupted.");
                } catch (ExecutionException failure) {
                    showDownloadError(rootMessage(failure));
                } catch (IOException rejected) {
                    clearFirmware();
                    showDownloadError(rejected.getMessage());
                }
            }
        };
        worker.addPropertyChangeListener(event -> {
            if ("progress".equals(event.getPropertyName()) && event.getNewValue() instanceof Integer value) {
                progressBar.setValue(value);
            }
        });
        worker.execute();
    }

    private void clearFirmware() {
        firmware = null;
        bundledFirmwareSelected = false;
        fileField.setText("");
        firmwareInfoLabel.setText("Choose a local .bin, HTTPS URL, or firmware preset.");
        safetyCheck.setSelected(false);
        updateFlashButton();
    }

    private void showPresetError(String message) {
        presetNoteLabel.setText("Could not load release assets.");
        statusLabel.setText(message);
        showMessage(message, "Firmware preset lookup failed", JOptionPane.ERROR_MESSAGE);
    }

    private void showDownloadError(String message) {
        statusLabel.setText("Download failed.");
        showMessage(message, "Download failed", JOptionPane.ERROR_MESSAGE);
    }

    private void startDetection() {
        String portName = selectedPortName();
        if (portName == null) {
            showMessage("Select a COM port first.");
            return;
        }
        detectedBootVersion = null;
        detectedPort = null;
        safetyCheck.setSelected(false);
        detectedLabel.setText("Detected radio: listening for bootloader…");
        statusLabel.setText("Put the radio into DFU mode and wait for detection.");
        setBusy(true);

        new SwingWorker<SerialDfuFlasher.DeviceInfo, Void>() {
            @Override
            protected SerialDfuFlasher.DeviceInfo doInBackground() throws Exception {
                return SerialDfuFlasher.detect(portName);
            }

            @Override
            protected void done() {
                setBusy(false);
                try {
                    SerialDfuFlasher.DeviceInfo info = get();
                    detectedBootVersion = info.version();
                    detectedPort = portName;
                    detectedLabel.setText("Detected radio: " + info.model() +
                            " | bootloader " + info.version());
                    statusLabel.setText(DfuProtocol.selectionMatches(info.version(), selectedModel())
                            ? "Radio identified. Check firmware target, then confirm the safety box."
                            : "Selected model does not match the detected bootloader.");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    showDetectionError("Radio detection was interrupted.");
                } catch (ExecutionException failure) {
                    detectedBootVersion = null;
                    detectedPort = null;
                    detectedLabel.setText("Detected radio: not found");
                    showDetectionError(rootMessage(failure));
                }
                updateFlashButton();
                updatePresetDownloadButton();
            }
        }.execute();
    }

    private void openScreenMirror() {
        String previouslySelectedPort = selectedPortName();
        refreshPorts();
        String portName = selectedPortName();
        if (portName == null) {
            showMessage(
                    "No serial ports are available. Reconnect the radio, then click Refresh.");
            return;
        }
        if (previouslySelectedPort == null) {
            showMessage(
                    "Choose the radio's current COM port, then click Screen mirror again.");
            return;
        }
        if (!previouslySelectedPort.equals(portName)) {
            showMessage(
                    "The selected port changed from " + previouslySelectedPort + " to " + portName +
                            " after refreshing. Verify that this is the radio's normal-mode port, then try again.",
                    "COM port changed", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        ScreenMirrorWindow.open(frame, portName);
    }

    private void startFlash() {
        String portName = selectedPortName();
        if (firmware == null || detectedBootVersion == null || portName == null) {
            return;
        }
        if (!portName.equals(detectedPort)) {
            showMessage("Detect the radio again on the currently selected COM port.");
            return;
        }
        if (!safetyCheck.isSelected()) {
            showMessage("Confirm that this firmware is intended for the detected model.");
            return;
        }
        if (!DfuProtocol.selectionMatches(detectedBootVersion, selectedModel())) {
            showMessage(
                    "Selected model does not match the detected bootloader.", "Firmware rejected",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }

        DfuProtocol.Target target = DfuProtocol.targetForBootloader(detectedBootVersion);
        if (bundledFirmwareSelected && target != DfuProtocol.Target.K5_LEGACY) {
            showMessage(
                    "The bundled F4HWN v4.3 image is built for UV-K5 V1/V2 only.",
                    "Firmware rejected", JOptionPane.ERROR_MESSAGE);
            return;
        }
        try {
            firmware.assertFitsTarget(target);
        } catch (IOException rejected) {
            showMessage(rejected.getMessage(),
                    "Firmware rejected", JOptionPane.ERROR_MESSAGE);
            return;
        }

        String message = "Detected: " + DfuProtocol.modelName(detectedBootVersion) +
                "\nBootloader: " + detectedBootVersion +
                "\nFirmware: " + firmware.source().getFileName() +
                "\nImage size: " + String.format("%,d", firmware.image().length) + " bytes" +
                "\nFirmware version: " + firmware.version() +
                (bundledFirmwareSelected
                        ? "\n\nThis bundled F4HWN v4.3 image is for UV-K5 V1/V2 only."
                        : "\n\nThe bootloader family and image size are checked, but a custom .bin may not identify its radio target.") +
                (firmware.hasAssetPack()
                        ? "\nThis bundle also requires an external asset upload after the firmware reboots. Keep the radio powered and connected to the same COM port until both steps finish."
                        : "") +
                "\nA wrong image can brick the radio.\n\nProceed with flashing?";
        Object[] options = {"Flash", "Cancel"};
        int answer = showOptions(message, "Confirm firmware flash",
                JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE, options, options[1]);
        if (answer != 0) {
            return;
        }

        String expectedVersion = detectedBootVersion;
        String modelSelection = selectedModel();
        FirmwareImage image = firmware;
        safetyCheck.setSelected(false);
        setBusy(true);
        progressBar.setValue(0);
        statusLabel.setText("Rechecking the bootloader before writing…");

        SwingWorker<SerialDfuFlasher.DeviceInfo, String> worker = new SwingWorker<>() {
            @Override
            protected SerialDfuFlasher.DeviceInfo doInBackground() throws Exception {
                return SerialDfuFlasher.flash(portName, expectedVersion, modelSelection, image,
                        (percentage, message) -> {
                            setProgress(percentage);
                            publish(message);
                        });
            }

            @Override
            protected void process(List<String> messages) {
                if (!messages.isEmpty()) {
                    statusLabel.setText(messages.get(messages.size() - 1));
                }
            }

            @Override
            protected void done() {
                setBusy(false);
                try {
                    SerialDfuFlasher.DeviceInfo device = get();
                    progressBar.setValue(100);
                    statusLabel.setText(firmware.hasAssetPack()
                            ? "Firmware and external asset installation complete."
                            : "Firmware write complete. The radio should reboot.");
                    showMessage(
                            "Flash complete for " + device.model() +
                                    (firmware.hasAssetPack()
                                            ? ". Firmware and external assets were installed; allow the radio to reboot before disconnecting."
                                            : ". Allow the radio to reboot before disconnecting the cable."),
                            "Flash complete", JOptionPane.INFORMATION_MESSAGE);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    showFlashError("Flashing was interrupted. Do not disconnect power if the radio is still in DFU mode.");
                } catch (ExecutionException failure) {
                    Throwable cause = failure.getCause();
                    if (cause instanceof SerialDfuFlasher.PartialFlashException partialFlash) {
                        showFlashError(partialFlash.getMessage());
                    } else {
                        showFlashError(rootMessage(failure) +
                                "\n\nDo not disconnect power if the radio is still in DFU mode.");
                    }
                }
            }
        };
        worker.addPropertyChangeListener(event -> {
            if ("progress".equals(event.getPropertyName()) && event.getNewValue() instanceof Integer value) {
                progressBar.setValue(value);
            }
        });
        worker.execute();
    }

    private void showDetectionError(String message) {
        statusLabel.setText(message);
        showMessage(message, "Radio detection failed", JOptionPane.ERROR_MESSAGE);
    }

    private void showFlashError(String message) {
        statusLabel.setText("Flashing failed; keep the radio powered and review the error.");
        showMessage(message, "Firmware flash failed", JOptionPane.ERROR_MESSAGE);
    }

    private void showMessage(Object message) {
        JOptionPane.showMessageDialog(frame, localize(message));
    }

    private void showMessage(Object message, String title, int messageType) {
        JOptionPane.showMessageDialog(frame, localize(message), UiText.text(title), messageType);
    }

    private int showConfirm(Object message, String title, int optionType, int messageType) {
        return JOptionPane.showConfirmDialog(frame, localize(message), UiText.text(title),
                optionType, messageType);
    }

    private int showOptions(String message, String title, int optionType, int messageType,
                            Object[] options, Object initialValue) {
        Object[] localizedOptions = new Object[options.length];
        for (int i = 0; i < options.length; i++) {
            localizedOptions[i] = localize(options[i]);
        }
        return JOptionPane.showOptionDialog(frame, localize(message), UiText.text(title),
                optionType, messageType, null, localizedOptions, localize(initialValue));
    }

    private static Object localize(Object value) {
        return value instanceof String text ? UiText.text(text) : value;
    }

    private void setBusy(boolean value) {
        busy = value;
        modelBox.setEnabled(!value);
        portBox.setEnabled(!value);
        refreshButton.setEnabled(!value);
        detectButton.setEnabled(!value);
        screenMirrorButton.setEnabled(!value);
        browseButton.setEnabled(!value);
        bundledFirmwareButton.setEnabled(!value);
        downloadButton.setEnabled(!value);
        urlField.setEnabled(!value);
        presetBox.setEnabled(!value);
        presetAssetBox.setEnabled(!value);
        refreshPresetsButton.setEnabled(!value && selectedPreset() != null);
        safetyCheck.setEnabled(!value);
        updateFlashButton();
        updatePresetDownloadButton();
    }

    private void updateFlashButton() {
        SerialDfuFlasher.PortChoice selectedPort = (SerialDfuFlasher.PortChoice) portBox.getSelectedItem();
        boolean ready = !busy && firmware != null && safetyCheck.isSelected() &&
                detectedBootVersion != null && selectedPort != null &&
                selectedPort.name().equals(detectedPort) &&
                DfuProtocol.selectionMatches(detectedBootVersion, selectedModel()) &&
                (!bundledFirmwareSelected ||
                        DfuProtocol.targetForBootloader(detectedBootVersion) == DfuProtocol.Target.K5_LEGACY);
        flashButton.setEnabled(ready);
    }

    private void updatePresetDownloadButton() {
        FirmwarePresets.Preset preset = selectedPreset();
        FirmwarePresets.Asset asset = (FirmwarePresets.Asset) presetAssetBox.getSelectedItem();
        DfuProtocol.Target target = currentRadioTarget();
        boolean modelMatches = detectedBootVersion == null ||
                DfuProtocol.selectionMatches(detectedBootVersion, selectedModel());
        if (preset == null) {
            downloadPresetButton.setToolTipText("Choose a firmware project first.");
        } else if (target == null) {
            downloadPresetButton.setToolTipText("Select a radio model or detect the radio first.");
        } else if (!modelMatches) {
            downloadPresetButton.setToolTipText("The selected model does not match the detected radio.");
        } else if (!preset.supports(target)) {
            downloadPresetButton.setToolTipText("This firmware project does not support the selected radio family.");
        } else {
            downloadPresetButton.setToolTipText("Download and validate the selected preset release.");
        }
        downloadPresetButton.setEnabled(!busy && modelMatches && preset != null && asset != null &&
                target != null && preset.supports(target) && asset.preset().equals(preset));
        refreshPresetsButton.setEnabled(!busy && preset != null);
    }

    private FirmwarePresets.Preset selectedPreset() {
        return (FirmwarePresets.Preset) presetBox.getSelectedItem();
    }

    private DfuProtocol.Target currentRadioTarget() {
        if (detectedBootVersion != null) {
            return DfuProtocol.targetForBootloader(detectedBootVersion);
        }
        return DfuProtocol.targetForModelSelection(selectedModel());
    }

    private String selectedModel() {
        Object selected = modelBox.getSelectedItem();
        return selected == null ? AUTO_DETECT : selected.toString();
    }

    private String selectedPortName() {
        SerialDfuFlasher.PortChoice selected = (SerialDfuFlasher.PortChoice) portBox.getSelectedItem();
        return selected == null ? null : selected.name();
    }

    private static String rootMessage(Exception failure) {
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null || message.isBlank() ? cause.getClass().getSimpleName() : message;
    }
}
