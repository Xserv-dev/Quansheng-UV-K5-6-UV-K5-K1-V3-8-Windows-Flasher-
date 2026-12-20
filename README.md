# Quansheng Firmware Flasher for Windows

A Java Swing desktop tool for downloading, checking, and flashing firmware for compatible Quansheng UV-K5 and UV-K1 radios. Choose a local `.bin` file, download from an HTTPS URL, or browse firmware releases from supported projects.

> **Caution:** Flashing incompatible firmware or interrupting a flash can damage your radio. Confirm the firmware is intended for your exact model and follow the radio manufacturer's instructions. Hardware flashing has not yet been validated on physical radios.

## Features

- Select a local firmware `.bin` or download one from an HTTPS URL.
- Browse recent firmware releases from preset projects; the app filters assets by radio family.
- Validate supported raw and XOR-packed firmware images, CRCs when present, and family-specific size limits.
- Detect the radio's bootloader and COM port before flashing.
- Refuse unrecognized bootloader versions and mismatched model selections.
- Verify preset download size and SHA-256 against GitHub release metadata when provided.
- Show download and flashing progress.

## Supported radios and presets

| Radio family | Preset projects | Preset handling |
| --- | --- | --- |
| UV-K5 V1/V2 | F4HWN, Egzumer, VUURWERK, LOSEHU | Supported `.bin` assets can be downloaded and loaded for direct flashing. Check the release notes for model variants. |
| UV-K5 V3 / UV-K1 | F4HWN Fusion/Service, CEC/F4HWN | Download only. These packages require the project-recommended UV Studio firmware and asset installation workflow; this tool will not flash them directly. |

The app also supports selecting a local image or using a direct HTTPS download URL. A valid file format does not guarantee that firmware is compatible with a particular radio.

Preset releases are looked up dynamically from the projects' GitHub releases. Only recent stable releases and matching `.bin` assets within the app's size limit are listed. Preset availability depends on the projects' current release assets and GitHub access.

## Run

1. Install Java 17 or newer.
2. Double-click [`Launch Flash Tool.bat`](Launch%20Flash%20Tool.bat).

The launcher uses the application JAR and libraries bundled in this folder. If the JAR is missing, it attempts to build it; that first-run build requires a JDK 17 or newer.

## Flash firmware

1. Put the radio into its bootloader/DFU mode:
   - **UV-K5 V1/V2:** hold PTT while powering on.
   - **UV-K5 V3 / UV-K1:** hold PTT and Side Key 2 while powering on.
2. Select the radio model or choose **Auto-detect**, select its COM port, and click **Detect bootloader**.
3. Browse for a `.bin`, enter a direct HTTPS `.bin` URL, or select a compatible preset release.
4. Confirm the firmware target, check the safety confirmation box, and click **Flash firmware**.
5. Keep the radio powered and connected until the app reports completion.

Do not disconnect the radio or interrupt power during a flash. If detection or compatibility checks fail, do not try to bypass them with another model selection.

## Build and test

To compile and package the app, double-click [`Build Flash Tool.bat`](Build%20Flash%20Tool.bat). A JDK 17 or newer is required.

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
