# Release notes — 1.2

## Highlights

- Added a Java desktop flasher for UV-K5 V1/V2, UV-K5 V3, and UV-K1 firmware, with bootloader/model checks and support for local images, HTTPS downloads, and supported project releases.
- Bundled the F4HWN Custom v4.3 firmware image for UV-K5 V1/V2.
- Added live radio-screen mirroring with PNG capture, keypad controls, and F1/F2 buttons.
- Added radio-speaker and PC audio routing controls.
- Added English, German, Simplified Chinese, and Japanese interface languages; the selection is remembered between launches.
- Added Windows and Linux launchers.
- Improved FWA1/FWAT external-asset installation by reconnecting after reboot and sending UART-safe asset chunks.

## Compatibility and cautions

- Screen streaming, keypad controls, audio routing, and external-asset installation require compatible radio firmware. See the README for firmware-specific requirements.
- The PTT test control is experimental and is not hold-to-talk. Remote PTT may be ignored or may behave differently depending on firmware.
- The bundled F4HWN Custom v4.3 image is for UV-K5 V1/V2 only.
