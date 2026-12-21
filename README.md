# Quansheng Firmware Flasher for Windows

A Java Swing desktop tool for downloading, checking, and flashing firmware for compatible Quansheng UV-K5 and UV-K1 radios. Choose a local `.bin` file, download from an HTTPS URL, or browse firmware releases from supported projects.

> **Caution:** Flashing incompatible firmware or interrupting a flash can damage your radio. Confirm the firmware is intended for your exact model and follow the radio manufacturer's instructions. Hardware flashing has not yet been validated on physical radios.

## Features

- Select a local firmware `.bin` or download one from an HTTPS URL.
- Load the workspace's custom F4HWN v4.3 firmware bundled in the application for UV-K5 V1/V2.
- Mirror the live 128×64 radio display over the serial connection and save snapshots as PNG.
- Browse recent firmware releases from preset projects; the app filters assets by radio family.
- Validate raw, XOR-packed, and FWA1/FWAT firmware/assets bundles, including package CRCs and firmware/asset build IDs.
- Detect the radio's bootloader and COM port before flashing.
- Refuse unrecognized bootloader versions and mismatched model selections.
- Verify preset download size and SHA-256 against GitHub release metadata when provided.
- Show download, internal-flash, and external-asset installation progress.
- Use the interface in English, German, Simplified Chinese, or Japanese; the selection is remembered between launches.

## Supported radios and presets

| Radio family | Preset projects | Preset handling |
| --- | --- | --- |
| UV-K5 V1/V2 | F4HWN, Egzumer, VUURWERK, LOSEHU | Supported `.bin` assets can be downloaded and loaded for direct flashing. Check the release notes for model variants. |
| UV-K5 V3 / UV-K1 | F4HWN Fusion/Service, CEC/F4HWN | FWA1/FWAT bundles are validated, then the internal image is flashed over DFU and the external asset pack is installed over the radio's serial connection. |

The app also supports selecting a local image or using a direct HTTPS download URL. A valid file format does not guarantee that firmware is compatible with a particular radio.

Preset releases are looked up dynamically from the projects' GitHub releases. Only recent stable releases and matching `.bin` assets within the app's size limit are listed. Preset availability depends on the projects' current release assets and GitHub access.

## Run

Install Java 17 or newer, then launch using the script for your operating system:

- Windows: double-click [`Launch Flash Tool.bat`](Launch%20Flash%20Tool.bat).
- Linux: run `chmod +x "Launch Flash Tool.sh"` once, then `./Launch\ Flash\ Tool.sh`.

The launcher uses the application JAR and libraries bundled in this folder. If the JAR is missing, it builds it; that first-run build requires a JDK 17 or newer. On Linux, ensure your user has permission to access the radio's serial device.

## Flash firmware

1. Put the radio into its bootloader/DFU mode:
   - **UV-K5 V1/V2:** hold PTT while powering on.
   - **UV-K5 V3 / UV-K1:** hold PTT and Side Key 2 while powering on.
2. Select the radio model or choose **Auto-detect**, select its COM port, and click **Detect bootloader**.
3. Browse for a `.bin`, enter a direct HTTPS `.bin` URL, or select a compatible preset release.
   - To use the firmware built with this workspace, click **Load bundled F4HWN**. It is the included 61,420-byte UV-K5 V1/V2 image with screen mirroring enabled.
4. Confirm the firmware target, check the safety confirmation box, and click **Flash firmware**.
5. Keep the radio powered and connected until the app reports completion. For an FWA1/FWAT bundle, the app first flashes the internal image, reconnects to the radio after reboot (including a changed serial-port name when the USB identity is available), then installs and validates its external assets. If the radio remains in bootloader mode, power-cycle it while keeping the cable connected.

Do not disconnect the radio or interrupt power during a flash. If detection or compatibility checks fail, do not try to bypass them with another model selection.

## Screen mirror

1. Connect the powered-on radio to its serial cable and select the corresponding COM port. Do not put it into DFU mode. After rebooting from DFU, refresh the port list; Windows may assign a different COM port to the running firmware.
2. Click **Screen mirror**. The viewer sends the firmware keepalive needed to maintain the display stream.
3. Use **Save PNG…** to capture the displayed 128×64 screen.
4. Once the serial connection opens, the on-screen keypad, F1, and F2 controls are enabled regardless of the selected radio model. Click for a short press or hold for a long press. Key commands require compatible K5Viewer firmware (typically UV-K5 V3); unsupported firmware may ignore them.
5. **Radio sound** routes audio to the radio; **PC** requests USB audio and plays it through the computer. PC audio uses 9.6 kHz mono and requires the KScope-compatible radio app 0.1.9 or newer. K5Viewer-only firmware may ignore these audio commands. Closing the mirror restores radio-speaker routing when PC audio was selected.
6. The red **PTT TEST** button sends one experimental short PTT command when clicked. CECHWN firmware rejects remote PTT; other firmware may transmit without automatically releasing. This is not hold-to-talk, and the app cannot confirm whether the radio accepted the command.

The bundled UV-K5 V1/V2 firmware has `ENABLE_FEAT_F4HWN_SCREENSHOT` enabled by default and streams changed blocks in the LCD's native page layout for the flasher to render. Other V1/V2 builds need that feature enabled. UV-K5 V3 builds need `ENABLE_FEAT_F4HWN_K5VIEWER` (enabled by the F4HWN Fusion build, but not the default Custom build); that feature also provides serial keypad injection. Stock firmware without the matching feature will not send screen data or accept keypad commands. Use a serial connection at 38400 baud.

Modern UV-K5 V3 / UV-K1 internal images are limited to 120,832 bytes (118 KiB); this is separate from the size of an FWA1/FWAT package, which also includes an external-flash asset pack and a trailer. The app verifies the package CRCs and build IDs before flashing. The asset step requires firmware with the F4HWN external-asset serial commands enabled. If the image is written but the asset step fails, keep the radio powered and finish/recover the package with UV Studio.

The exact bootloader version `7.00.07` is supported for UV-K5 V3 / UV-K1(8) V3. The legacy `2.00.064` version is mapped to UV-K5 V1; its known malformed display form `2.00.06�4` is normalized to that version. Detection ignores non-ASCII trailing bytes in the fixed-width version field, but still rejects unknown printable suffixes and unlisted versions.

## Build and test

To compile and package the app, double-click [`Build Flash Tool.bat`](Build%20Flash%20Tool.bat). A JDK 17 or newer is required. The build copies the workspace's top-level `f4hwn.bin` into the application JAR; rebuild the firmware first to include a newer image.

Run the offline self-tests from this folder:

```powershell
java -cp "build\uv-k5-firmware-flasher.jar;lib\*" com.quansheng.flasher.FlashToolApp --self-test
```

The optional `--preset-online-test` argument checks GitHub release access and requires an internet connection.

## Dependencies and protocol references

The application bundles jSerialComm 2.11.4 and Gson 2.13.2. Their licenses and notices are in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) and `lib`.

The serial protocol and image validation are informed by:

- [quansheng_toolkit](https://github.com/knoinok/quansheng_toolkit) — newer PY32 DFU framing, bootloader versions, and firmware formats.
- [k5prog](https://github.com/sq5bpf/k5prog) — legacy UV-K5 bootloader and firmware image limits.

This app implements its serial protocol directly; it does not bundle or launch either project.
