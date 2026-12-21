package com.quansheng.flasher;

import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.UIManager;
import javax.swing.text.JTextComponent;
import javax.swing.border.TitledBorder;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class UiText {
    enum Language {
        ENGLISH("en", "English"),
        GERMAN("de", "Deutsch"),
        CHINESE("zh", "简体中文"),
        JAPANESE("ja", "日本語");

        private final String code;
        private final String displayName;

        Language(String code, String displayName) {
            this.code = code;
            this.displayName = displayName;
        }

        @Override
        public String toString() {
            return displayName;
        }

        private static Language fromCode(String code) {
            for (Language language : values()) {
                if (language.code.equals(code)) {
                    return language;
                }
            }
            return null;
        }
    }

    private static final String PREF_LANGUAGE = "ui-language";
    private static final String BOUND = "ui-text-bound";
    private static final String SOURCE_TEXT = "ui-text-source";
    private static final String SOURCE_TOOLTIP = "ui-tooltip-source";
    private static final String SOURCE_BORDER = "ui-border-source";
    private static final String UPDATING = "ui-text-updating";
    private static final Pattern TEMPLATE_PLACEHOLDER = Pattern.compile("%,d|%[sd]");
    private static final Preferences PREFERENCES = Preferences.userNodeForPackage(UiText.class);
    private static final Map<String, String[]> TRANSLATIONS = translations();
    private static final List<TextTemplate> TEMPLATES = templates();
    private static final Map<JComponent, Boolean> COMPONENTS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<JFrame, String> WINDOWS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<JFrame, Boolean> WINDOW_UPDATING =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile Language language = Language.ENGLISH;

    private UiText() {
    }

    static void initialize() {
        String saved = PREFERENCES.get(PREF_LANGUAGE, "");
        Language configured = Language.fromCode(saved);
        language = configured == null ? fromSystemLocale() : configured;
        applySwingDefaults();
    }

    static Language currentLanguage() {
        return language;
    }

    static Language[] languages() {
        return Language.values();
    }

    static void setLanguage(Language selected) {
        if (selected == null || selected == language) {
            return;
        }
        language = selected;
        PREFERENCES.put(PREF_LANGUAGE, selected.code);
        applySwingDefaults();
        refreshComponents();
    }

    static String text(String source) {
        return text(source, language);
    }

    static String text(String source, Language targetLanguage) {
        if (source == null) {
            return null;
        }
        String[] exact = TRANSLATIONS.get(source);
        if (exact != null) {
            return exact[targetLanguage.ordinal()];
        }
        for (TextTemplate template : TEMPLATES) {
            Matcher matcher = template.pattern().matcher(source);
            if (matcher.matches()) {
                String translated = template.translations()[targetLanguage.ordinal()];
                Matcher placeholders = TEMPLATE_PLACEHOLDER.matcher(translated);
                StringBuilder result = new StringBuilder();
                int position = 0;
                int group = 1;
                while (placeholders.find()) {
                    result.append(translated, position, placeholders.start());
                    String value = matcher.group(group++);
                    if (placeholders.group().equals("%,d") || placeholders.group().equals("%d")) {
                        value = String.format(localeFor(targetLanguage),
                                placeholders.group().equals("%,d") ? "%,d" : "%d",
                                Long.parseLong(value.replace(",", "")));
                    }
                    result.append(value);
                    position = placeholders.end();
                }
                return result.append(translated, position, translated.length()).toString();
            }
        }
        return source;
    }

    static void install(JFrame window) {
        String sourceTitle = window.getTitle();
        WINDOWS.put(window, sourceTitle);
        window.addPropertyChangeListener("title", event -> {
            if (event.getSource() instanceof JFrame changed &&
                    !Boolean.TRUE.equals(WINDOW_UPDATING.get(changed))) {
                String source = (String) event.getNewValue();
                WINDOWS.put(changed, source);
                applyWindowTitle(changed, source);
            }
        });
        applyWindowTitle(window, sourceTitle);
        install(window.getContentPane());
    }

    private static void install(Component component) {
        if (component instanceof JComponent swingComponent) {
            bind(swingComponent);
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                install(child);
            }
        }
    }

    private static void bind(JComponent component) {
        if (Boolean.TRUE.equals(component.getClientProperty(BOUND))) {
            return;
        }
        component.putClientProperty(BOUND, Boolean.TRUE);
        COMPONENTS.put(component, Boolean.TRUE);

        String sourceText = componentText(component);
        if (sourceText != null) {
            component.putClientProperty(SOURCE_TEXT, sourceText);
            component.addPropertyChangeListener("text", event -> {
                if (event.getSource() instanceof JComponent changed &&
                        !Boolean.TRUE.equals(changed.getClientProperty(UPDATING))) {
                    changed.putClientProperty(SOURCE_TEXT, event.getNewValue());
                    applyText(changed);
                }
            });
        }

        String tooltip = component.getToolTipText();
        if (tooltip != null) {
            component.putClientProperty(SOURCE_TOOLTIP, tooltip);
        }
        component.addPropertyChangeListener("toolTipText", event -> {
            if (event.getSource() instanceof JComponent changed &&
                    !Boolean.TRUE.equals(changed.getClientProperty(UPDATING))) {
                changed.putClientProperty(SOURCE_TOOLTIP, event.getNewValue());
                applyTooltip(changed);
            }
        });
        component.addPropertyChangeListener("border", event -> {
            if (event.getSource() instanceof JComponent changed) {
                rememberBorderTitle(changed);
                applyBorderTitle(changed);
            }
        });
        rememberBorderTitle(component);
        apply(component);
    }

    private static void refreshComponents() {
        synchronized (COMPONENTS) {
            for (JComponent component : new ArrayList<>(COMPONENTS.keySet())) {
                if (component != null) {
                    apply(component);
                }
            }
        }
        synchronized (WINDOWS) {
            for (Map.Entry<JFrame, String> entry : new ArrayList<>(WINDOWS.entrySet())) {
                if (entry.getKey() != null) {
                    applyWindowTitle(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    private static void apply(JComponent component) {
        applyText(component);
        applyTooltip(component);
        applyBorderTitle(component);
        component.repaint();
    }

    private static void applyText(JComponent component) {
        String source = (String) component.getClientProperty(SOURCE_TEXT);
        if (source == null) {
            return;
        }
        String translated = text(source);
        if (translated.equals(componentText(component))) {
            return;
        }
        component.putClientProperty(UPDATING, Boolean.TRUE);
        setComponentText(component, translated);
        component.putClientProperty(UPDATING, Boolean.FALSE);
    }

    private static void applyTooltip(JComponent component) {
        String source = (String) component.getClientProperty(SOURCE_TOOLTIP);
        if (source == null) {
            return;
        }
        String translated = text(source);
        if (translated.equals(component.getToolTipText())) {
            return;
        }
        component.putClientProperty(UPDATING, Boolean.TRUE);
        component.setToolTipText(translated);
        component.putClientProperty(UPDATING, Boolean.FALSE);
    }

    private static void rememberBorderTitle(JComponent component) {
        if (component.getBorder() instanceof TitledBorder border) {
            component.putClientProperty(SOURCE_BORDER, border.getTitle());
        } else {
            component.putClientProperty(SOURCE_BORDER, null);
        }
    }

    private static void applyBorderTitle(JComponent component) {
        String source = (String) component.getClientProperty(SOURCE_BORDER);
        if (source != null && component.getBorder() instanceof TitledBorder border) {
            border.setTitle(text(source));
            component.repaint();
        }
    }

    private static String componentText(JComponent component) {
        if (component instanceof AbstractButton button) {
            return button.getText();
        }
        if (component instanceof JLabel label) {
            return label.getText();
        }
        if (component instanceof JTextComponent textComponent) {
            return textComponent.getText();
        }
        return null;
    }

    private static void setComponentText(JComponent component, String value) {
        if (component instanceof AbstractButton button) {
            button.setText(value);
        } else if (component instanceof JLabel label) {
            label.setText(value);
        } else if (component instanceof JTextComponent textComponent) {
            textComponent.setText(value);
        }
    }

    private static Language fromSystemLocale() {
        return switch (Locale.getDefault().getLanguage()) {
            case "de" -> Language.GERMAN;
            case "zh" -> Language.CHINESE;
            case "ja" -> Language.JAPANESE;
            default -> Language.ENGLISH;
        };
    }

    private static Locale localeFor(Language targetLanguage) {
        return switch (targetLanguage) {
            case GERMAN -> Locale.GERMANY;
            case CHINESE -> Locale.SIMPLIFIED_CHINESE;
            case JAPANESE -> Locale.JAPAN;
            case ENGLISH -> Locale.US;
        };
    }

    private static void applyWindowTitle(JFrame window, String source) {
        WINDOW_UPDATING.put(window, Boolean.TRUE);
        window.setTitle(text(source));
        WINDOW_UPDATING.put(window, Boolean.FALSE);
    }

    private static void applySwingDefaults() {
        UIManager.put("OptionPane.okButtonText", text("OK"));
        UIManager.put("OptionPane.cancelButtonText", text("Cancel"));
        UIManager.put("OptionPane.yesButtonText", text("Yes"));
        UIManager.put("OptionPane.noButtonText", text("No"));
    }

    private static List<TextTemplate> templates() {
        List<TextTemplate> templates = new ArrayList<>();
        for (Map.Entry<String, String[]> entry : TRANSLATIONS.entrySet()) {
            String source = entry.getKey();
            if (!TEMPLATE_PLACEHOLDER.matcher(source).find()) {
                continue;
            }
            StringBuilder regex = new StringBuilder("^");
            int position = 0;
            Matcher placeholder = TEMPLATE_PLACEHOLDER.matcher(source);
            while (placeholder.find()) {
                regex.append(Pattern.quote(source.substring(position, placeholder.start())));
                regex.append(placeholder.group().equals("%s") ? "(.*?)" : "([0-9,]+)");
                position = placeholder.end();
            }
            regex.append(Pattern.quote(source.substring(position))).append('$');
            templates.add(new TextTemplate(Pattern.compile(regex.toString()), entry.getValue(),
                    source.length()));
        }
        templates.sort((left, right) -> Integer.compare(right.specificity(), left.specificity()));
        return List.copyOf(templates);
    }

    private record TextTemplate(Pattern pattern, String[] translations, int specificity) {
    }

    private static Map<String, String[]> translations() {
        Map<String, String[]> map = new java.util.LinkedHashMap<>();
        add(map, "Language:", "Sprache:", "语言：", "言語：");
        add(map, "OK", "OK", "确定", "OK");
        add(map, "Yes", "Ja", "是", "はい");
        add(map, "No", "Nein", "否", "いいえ");
        add(map, "Choose interface language", "Oberflächensprache auswählen", "选择界面语言", "表示言語を選択");
        add(map, "English", "English", "English", "English");
        add(map, "Quansheng Firmware Flasher", "Quansheng-Firmware-Flasher", "Quansheng 固件刷写工具", "Quansheng ファームウェア書き込みツール");
        add(map, "QUANSHENG FIRMWARE FLASHER", "QUANSHENG-FIRMWARE-FLASHER", "泉盛固件刷写工具", "泉盛ファームウェア書き込みツール");
        add(map, "Warning:", "Warnung:", "警告：", "警告：");
        add(map, "<html><b>Warning:</b> wrong firmware can permanently brick a radio. Unknown bootloaders, model mismatches, and images outside supported size limits are blocked.</html>",
                "<html><b>Warnung:</b> Falsche Firmware kann ein Funkgerät dauerhaft unbrauchbar machen. Unbekannte Bootloader, Modellabweichungen und Images außerhalb der unterstützten Größen werden blockiert.</html>",
                "<html><b>警告：</b>错误的固件可能永久损坏对讲机。未知引导程序、型号不匹配以及超出支持大小的映像都会被阻止。</html>",
                "<html><b>警告：</b>誤ったファームウェアは無線機を恒久的に使用不能にする可能性があります。不明なブートローダー、モデル不一致、対応サイズ外のイメージは書き込みを拒否します。</html>");
        add(map, "Radio", "Funkgerät", "对讲机", "無線機");
        add(map, "Model:", "Modell:", "型号：", "モデル：");
        add(map, "COM port:", "COM-Anschluss:", "COM 端口：", "COM ポート：");
        add(map, "Auto-detect", "Automatisch erkennen", "自动检测", "自動検出");
        add(map, "UV-K5 V1/V2 (legacy)", "UV-K5 V1/V2 (älteres Modell)", "UV-K5 V1/V2（旧款）", "UV-K5 V1/V2（旧型）");
        add(map, "UV-K5 V3 / UV-K1(8) V3", "UV-K5 V3 / UV-K1(8) V3", "UV-K5 V3 / UV-K1(8) V3", "UV-K5 V3 / UV-K1(8) V3");
        add(map, "UV-K1 (standard)", "UV-K1 (Standard)", "UV-K1（标准版）", "UV-K1（標準）");
        add(map, "Refresh", "Aktualisieren", "刷新", "更新");
        add(map, "Detect bootloader", "Bootloader erkennen", "检测引导程序", "ブートローダーを検出");
        add(map, "Screen mirror", "Bildschirm spiegeln", "屏幕镜像", "画面ミラーリング");
        add(map, "Show the radio's live LCD over its serial connection.", "Live-LCD des Funkgeräts über die serielle Verbindung anzeigen.", "通过串口显示对讲机的实时 LCD 屏幕。", "シリアル接続で無線機のLCD画面を表示します。");
        add(map, "Detected radio: not checked", "Erkanntes Funkgerät: nicht geprüft", "检测到的对讲机：尚未检查", "検出された無線機：未確認");
        add(map, "Detected radio: listening for bootloader…", "Erkanntes Funkgerät: warte auf Bootloader…", "检测到的对讲机：正在等待引导程序…", "検出された無線機：ブートローダーを待機中…");
        add(map, "Detected radio: not found", "Erkanntes Funkgerät: nicht gefunden", "检测到的对讲机：未找到", "検出された無線機：見つかりません");
        add(map, "Detected radio: %s | bootloader %s", "Erkanntes Funkgerät: %s | Bootloader %s", "检测到的对讲机：%s | 引导程序 %s", "検出された無線機：%s | ブートローダー %s");
        add(map, "Firmware image", "Firmware-Image", "固件映像", "ファームウェアイメージ");
        add(map, "Choose a firmware file or download one from an HTTPS URL.", "Firmware-Datei auswählen oder über eine HTTPS-URL herunterladen.", "选择固件文件或通过 HTTPS URL 下载。", "ファームウェアファイルを選択するか、HTTPS URLからダウンロードしてください。");
        add(map, "Detected:", "Erkanntes Gerät:", "检测到：", "検出：");
        add(map, "Bootloader:", "Bootloader:", "引导程序：", "ブートローダー：");
        add(map, "Firmware:", "Firmware:", "固件：", "ファームウェア：");
        add(map, "Image size:", "Imagegröße:", "映像大小：", "イメージサイズ：");
        add(map, "Firmware version:", "Firmware-Version:", "固件版本：", "ファームウェアバージョン：");
        add(map, "Image size: %,d bytes", "Imagegröße: %,d Bytes", "映像大小：%,d 字节", "イメージサイズ：%,d バイト");
        add(map, "Local .bin:", "Lokale .bin-Datei:", "本地 .bin 文件：", "ローカル .bin：");
        add(map, "Browse…", "Durchsuchen…", "浏览…", "参照…");
        add(map, "Load bundled F4HWN", "Enthaltene F4HWN laden", "加载内置 F4HWN", "同梱のF4HWNを読み込む");
        add(map, "Load the F4HWN v4.3 firmware bundled in this application.", "Die in dieser Anwendung enthaltene F4HWN v4.3-Firmware laden.", "加载此应用内置的 F4HWN v4.3 固件。", "このアプリに同梱されたF4HWN v4.3ファームウェアを読み込みます。");
        add(map, "Download URL:", "Download-URL:", "下载 URL：", "ダウンロードURL：");
        add(map, "Enter a direct HTTPS URL to a firmware .bin file.", "Direkte HTTPS-URL zu einer Firmware-.bin-Datei eingeben.", "输入固件 .bin 文件的 HTTPS 直链。", "ファームウェア .bin の直接HTTPS URLを入力します。");
        add(map, "Download…", "Herunterladen…", "下载…", "ダウンロード…");
        add(map, "Preset:", "Voreinstellung:", "预设：", "プリセット：");
        add(map, "Find releases", "Versionen suchen", "查找发布版本", "リリースを検索");
        add(map, "Download preset", "Voreinstellung herunterladen", "下载预设固件", "プリセットをダウンロード");
        add(map, "Choose a project to browse its latest GitHub release assets.", "Projekt auswählen, um die neuesten GitHub-Release-Dateien anzuzeigen.", "选择项目以浏览其最新 GitHub 发布资源。", "プロジェクトを選択して最新のGitHubリリースを表示します。");
        add(map, "I have confirmed this firmware is intended for the detected radio model.", "Ich bestätige, dass diese Firmware für das erkannte Funkgerätemodell bestimmt ist.", "我已确认此固件适用于检测到的对讲机型号。", "このファームウェアが検出された無線機向けであることを確認しました。");
        add(map, "Flash firmware", "Firmware schreiben", "刷写固件", "ファームウェアを書き込む");
        add(map, "DFU mode: UV-K5 V1/V2: hold PTT while powering on. UV-K5 V3 / UV-K1: hold PTT + Side Key 2 while powering on. Keep the radio powered until completion.",
                "DFU-Modus: UV-K5 V1/V2: Beim Einschalten PTT gedrückt halten. UV-K5 V3 / UV-K1: Beim Einschalten PTT + Seitentaste 2 gedrückt halten. Funkgerät bis zum Abschluss eingeschaltet lassen.",
                "DFU 模式：UV-K5 V1/V2：开机时按住 PTT。UV-K5 V3 / UV-K1：开机时按住 PTT + 侧键 2。请保持对讲机通电直至完成。",
                "DFUモード：UV-K5 V1/V2はPTTを押しながら電源を入れます。UV-K5 V3 / UV-K1はPTTとサイドキー2を押しながら電源を入れます。完了まで電源を切らないでください。");
        add(map, "Ready.", "Bereit.", "就绪。", "準備完了。");
        add(map, "Operation in progress", "Vorgang läuft", "操作进行中", "処理中");
        add(map, "Wait for the current operation to finish before closing the flasher.", "Warten Sie, bis der aktuelle Vorgang abgeschlossen ist, bevor Sie den Flasher schließen.", "请等待当前操作完成后再关闭刷写工具。", "書き込みツールを閉じる前に、現在の処理が完了するまでお待ちください。");
        add(map, "Select firmware image", "Firmware-Image auswählen", "选择固件映像", "ファームウェアイメージを選択");
        add(map, "Firmware images (*.bin)", "Firmware-Images (*.bin)", "固件映像 (*.bin)", "ファームウェアイメージ (*.bin)");
        add(map, "Firmware loaded. Detect the radio before flashing.", "Firmware geladen. Funkgerät vor dem Schreiben erkennen.", "固件已加载。刷写前请先检测对讲机。", "ファームウェアを読み込みました。書き込み前に無線機を検出してください。");
        add(map, "Invalid or unsupported firmware image.", "Ungültiges oder nicht unterstütztes Firmware-Image.", "固件映像无效或不受支持。", "無効または未対応のファームウェアイメージです。");
        add(map, "Firmware file rejected", "Firmware-Datei abgelehnt", "固件文件已拒绝", "ファームウェアファイルを拒否しました");
        add(map, "Bundled F4HWN Custom v4.3", "Enthaltene F4HWN Custom v4.3", "内置 F4HWN Custom v4.3", "同梱F4HWN Custom v4.3");
        add(map, "%s | %,d bytes | UV-K5 V1/V2 only", "%s | %,d Bytes | nur UV-K5 V1/V2", "%s | %,d 字节 | 仅适用于 UV-K5 V1/V2", "%s | %,d バイト | UV-K5 V1/V2専用");
        add(map, "%s | %,d bytes | %s", "%s | %,d Bytes | %s", "%s | %,d 字节 | %s", "%s | %,d バイト | %s");
        add(map, "%s | %,d-byte image + %,d-byte assets (%,d total) | %s",
                "%s | Image: %,d Bytes + Assets: %,d Bytes (%,d gesamt) | %s",
                "%s | 固件映像：%,d 字节 + 资源：%,d 字节（总计 %,d）| %s",
                "%s | イメージ：%,d バイト + アセット：%,d バイト（合計 %,d）| %s");
        add(map, "Bundled F4HWN firmware loaded. Detect the radio before flashing.", "Enthaltene F4HWN-Firmware geladen. Funkgerät vor dem Schreiben erkennen.", "内置 F4HWN 固件已加载。刷写前请先检测对讲机。", "同梱F4HWNファームウェアを読み込みました。書き込み前に無線機を検出してください。");
        add(map, "Bundled F4HWN firmware is unavailable.", "Enthaltene F4HWN-Firmware ist nicht verfügbar.", "内置 F4HWN 固件不可用。", "同梱F4HWNファームウェアを利用できません。");
        add(map, "Bundled firmware unavailable", "Enthaltene Firmware nicht verfügbar", "内置固件不可用", "同梱ファームウェアを利用できません");
        add(map, "Invalid URL", "Ungültige URL", "URL 无效", "無効なURL");
        add(map, "Only direct HTTPS firmware URLs are allowed.", "Nur direkte HTTPS-Firmware-URLs sind zulässig.", "仅允许直接 HTTPS 固件 URL。", "直接HTTPSのファームウェアURLのみ使用できます。");
        add(map, "Choose a local .bin, HTTPS URL, or firmware preset.", "Lokale .bin-Datei, HTTPS-URL oder Firmware-Voreinstellung auswählen.", "选择本地 .bin、HTTPS URL 或固件预设。", "ローカル .bin、HTTPS URL、またはファームウェアプリセットを選択します。");
        add(map, "Downloaded external-tool package; not loaded for direct flashing.", "Paket für externes Tool heruntergeladen; nicht zum direkten Schreiben geladen.", "外部工具固件包已下载；不会用于直接刷写。", "外部ツール用パッケージをダウンロードしました。直接書き込みには使用しません。");
        add(map, "Download complete; firmware image validated.", "Download abgeschlossen; Firmware-Image geprüft.", "下载完成；固件映像已验证。", "ダウンロード完了。ファームウェアイメージを検証しました。");
        add(map, "Could not load release assets.", "Release-Dateien konnten nicht geladen werden.", "无法加载发布资源。", "リリースファイルを読み込めませんでした。");
        add(map, "Download failed.", "Download fehlgeschlagen.", "下载失败。", "ダウンロードに失敗しました。");
        add(map, "Download failed", "Download fehlgeschlagen", "下载失败", "ダウンロード失敗");
        add(map, "Connecting to HTTPS server…", "Verbindung zum HTTPS-Server…", "正在连接 HTTPS 服务器…", "HTTPSサーバーに接続中…");
        add(map, "Put the radio into DFU mode and wait for detection.", "Funkgerät in den DFU-Modus versetzen und Erkennung abwarten.", "请将对讲机置于 DFU 模式并等待检测。", "無線機をDFUモードにして検出を待ってください。");
        add(map, "Flashing failed; keep the radio powered and review the error.", "Schreiben fehlgeschlagen; Funkgerät eingeschaltet lassen und Fehler prüfen.", "刷写失败；请保持对讲机通电并查看错误信息。", "書き込みに失敗しました。無線機の電源を保ち、エラーを確認してください。");
        add(map, "Firmware loaded. Detect the radio before flashing.", "Firmware geladen. Funkgerät vor dem Schreiben erkennen.", "固件已加载。刷写前请先检测对讲机。", "ファームウェアを読み込みました。書き込み前に無線機を検出してください。");
        add(map, "Bundled F4HWN firmware loaded. Detect the radio before flashing.", "Enthaltene F4HWN-Firmware geladen. Funkgerät vor dem Schreiben erkennen.", "内置 F4HWN 固件已加载。刷写前请先检测对讲机。", "同梱F4HWNファームウェアを読み込みました。書き込み前に無線機を検出してください。");
        add(map, "Bundled F4HWN firmware is unavailable.", "Enthaltene F4HWN-Firmware ist nicht verfügbar.", "内置 F4HWN 固件不可用。", "同梱F4HWNファームウェアを利用できません。");
        add(map, "This project is not intended for the selected radio family.", "Dieses Projekt ist nicht für die ausgewählte Funkgerätefamilie bestimmt.", "此项目不适用于所选对讲机系列。", "このプロジェクトは選択した無線機シリーズ向けではありません。");
        add(map, "Select a release asset.", "Release-Datei auswählen.", "请选择发布资源。", "リリースファイルを選択してください。");
        add(map, "Selected model does not match the detected bootloader.", "Ausgewähltes Modell stimmt nicht mit dem erkannten Bootloader überein.", "所选型号与检测到的引导程序不匹配。", "選択したモデルが検出されたブートローダーと一致しません。");
        add(map, "Confirm that this firmware is intended for the detected model.", "Bestätigen, dass diese Firmware für das erkannte Modell bestimmt ist.", "请确认此固件适用于检测到的型号。", "このファームウェアが検出されたモデル向けであることを確認してください。");
        add(map, "Choose a firmware project first.", "Zuerst ein Firmware-Projekt auswählen.", "请先选择固件项目。", "先にファームウェアプロジェクトを選択してください。");
        add(map, "Download and validate the selected preset release.", "Ausgewählte Voreinstellung herunterladen und prüfen.", "下载并验证所选预设版本。", "選択したプリセットのリリースをダウンロードして検証します。");
        add(map, "Choose a project to browse its latest GitHub release assets.", "Projekt auswählen, um die neuesten GitHub-Release-Dateien anzuzeigen.", "选择项目以浏览其最新 GitHub 发布资源。", "プロジェクトを選択して最新のGitHubリリースを表示します。");
        add(map, "This project is not intended for the selected radio family.", "Dieses Projekt ist nicht für die ausgewählte Funkgerätefamilie bestimmt.", "此项目不适用于所选对讲机系列。", "このプロジェクトは選択した無線機シリーズ向けではありません。");
        add(map, "Select a firmware project first.", "Zuerst ein Firmware-Projekt auswählen.", "请先选择固件项目。", "先にファームウェアプロジェクトを選択してください。");
        add(map, "Looking up %s releases on GitHub…", "Suche nach %s-Versionen auf GitHub…", "正在 GitHub 上查找 %s 发布版本…", "GitHubで%sのリリースを検索中…");
        add(map, " Select a release asset.", " Release-Datei auswählen.", " 请选择发布资源。", " リリースファイルを選択してください。");
        add(map, "Release assets loaded from %s.", "Release-Dateien von %s geladen.", "已从 %s 加载发布资源。", "%s からリリースファイルを読み込みました。");
        add(map, "Release lookup was interrupted.", "Suche nach Releases wurde unterbrochen.", "发布版本查询已中断。", "リリースの検索が中断されました。");
        add(map, "This firmware preset is not for the selected radio family.", "Diese Firmware-Voreinstellung ist nicht für die ausgewählte Funkgerätefamilie.", "此固件预设不适用于所选对讲机系列。", "このファームウェアプリセットは選択した無線機シリーズ向けではありません。");
        add(map, "Model mismatch", "Modell stimmt nicht überein", "型号不匹配", "モデルが一致しません");
        add(map, "External flashing tool required", "Externes Flash-Tool erforderlich", "需要外部刷写工具", "外部書き込みツールが必要です");
        add(map, "Save firmware download", "Firmware-Download speichern", "保存固件下载", "ファームウェアのダウンロードを保存");
        add(map, "Firmware package (*.bin)", "Firmware-Paket (*.bin)", "固件包 (*.bin)", "ファームウェアパッケージ (*.bin)");
        add(map, "Connecting to HTTPS server…", "Verbindung zum HTTPS-Server…", "正在连接 HTTPS 服务器…", "HTTPSサーバーに接続中…");
        add(map, "Downloaded external-tool package; not loaded for direct flashing.", "Paket für externes Tool heruntergeladen; nicht zum direkten Schreiben geladen.", "外部工具固件包已下载；不会用于直接刷写。", "外部ツール用パッケージをダウンロードしました。直接書き込みには使用しません。");
        add(map, "Package downloaded. Install it with the firmware project's recommended tool.", "Paket heruntergeladen. Mit dem empfohlenen Tool des Firmware-Projekts installieren.", "固件包已下载。请使用固件项目推荐的工具安装。", "パッケージをダウンロードしました。ファームウェアプロジェクト推奨のツールでインストールしてください。");
        add(map, "Download complete; firmware image validated.", "Download abgeschlossen; Firmware-Image geprüft.", "下载完成；固件映像已验证。", "ダウンロード完了。ファームウェアイメージを検証しました。");
        add(map, "Choose a local .bin, HTTPS URL, or firmware preset.", "Lokale .bin-Datei, HTTPS-URL oder Firmware-Voreinstellung auswählen.", "选择本地 .bin、HTTPS URL 或固件预设。", "ローカル .bin、HTTPS URL、またはファームウェアプリセットを選択します。");
        add(map, "Could not load release assets.", "Release-Dateien konnten nicht geladen werden.", "无法加载发布资源。", "リリースファイルを読み込めませんでした。");
        add(map, "Firmware preset lookup failed", "Suche nach Firmware-Voreinstellungen fehlgeschlagen", "固件预设查询失败", "ファームウェアプリセットの検索に失敗しました");
        add(map, "Download failed.", "Download fehlgeschlagen.", "下载失败。", "ダウンロードに失敗しました。");
        add(map, "Select a COM port first.", "Zuerst einen COM-Anschluss auswählen.", "请先选择 COM 端口。", "先にCOMポートを選択してください。");
        add(map, "Put the radio into DFU mode and wait for detection.", "Funkgerät in den DFU-Modus versetzen und Erkennung abwarten.", "请将对讲机置于 DFU 模式并等待检测。", "無線機をDFUモードにして検出を待ってください。");
        add(map, "Radio identified. Check firmware target, then confirm the safety box.", "Funkgerät erkannt. Firmware-Ziel prüfen und Sicherheitsbestätigung aktivieren.", "已识别对讲机。请检查固件目标并勾选安全确认框。", "無線機を識別しました。ファームウェアの対象を確認し、安全確認にチェックしてください。");
        add(map, "Selected model does not match the detected bootloader.", "Ausgewähltes Modell stimmt nicht mit dem erkannten Bootloader überein.", "所选型号与检测到的引导程序不匹配。", "選択したモデルが検出されたブートローダーと一致しません。");
        add(map, "No serial ports are available. Reconnect the radio, then click Refresh.", "Keine seriellen Anschlüsse verfügbar. Funkgerät erneut verbinden und Aktualisieren wählen.", "没有可用串口。请重新连接对讲机，然后点击刷新。", "シリアルポートがありません。無線機を再接続して「更新」をクリックしてください。");
        add(map, "Choose the radio's current COM port, then click Screen mirror again.", "Aktuellen COM-Anschluss des Funkgeräts auswählen und erneut Bildschirm spiegeln wählen.", "请选择对讲机当前的 COM 端口，然后再次点击屏幕镜像。", "無線機の現在のCOMポートを選び、もう一度画面ミラーリングをクリックしてください。");
        add(map, "COM port changed", "COM-Anschluss geändert", "COM 端口已更改", "COMポートが変更されました");
        add(map, "Detect the radio again on the currently selected COM port.", "Funkgerät am aktuell ausgewählten COM-Anschluss erneut erkennen.", "请在当前所选 COM 端口上重新检测对讲机。", "現在選択されているCOMポートで無線機を再検出してください。");
        add(map, "Confirm that this firmware is intended for the detected model.", "Bestätigen, dass diese Firmware für das erkannte Modell bestimmt ist.", "请确认此固件适用于检测到的型号。", "このファームウェアが検出されたモデル向けであることを確認してください。");
        add(map, "Firmware rejected", "Firmware abgelehnt", "固件已拒绝", "ファームウェアを拒否しました");
        add(map, "The bundled F4HWN v4.3 image is built for UV-K5 V1/V2 only.", "Das enthaltene F4HWN v4.3-Image ist nur für UV-K5 V1/V2 erstellt.", "内置 F4HWN v4.3 映像仅适用于 UV-K5 V1/V2。", "同梱のF4HWN v4.3イメージはUV-K5 V1/V2専用です。");
        add(map, "Confirm firmware flash", "Firmware-Schreiben bestätigen", "确认刷写固件", "ファームウェア書き込みの確認");
        add(map, "Flash", "Schreiben", "刷写", "書き込み");
        add(map, "Cancel", "Abbrechen", "取消", "キャンセル");
        add(map, "Rechecking the bootloader before writing…", "Bootloader wird vor dem Schreiben erneut geprüft…", "正在写入前重新检查引导程序…", "書き込み前にブートローダーを再確認中…");
        add(map, "Firmware and external asset installation complete.", "Firmware und externe Assets wurden installiert.", "固件和外部资源安装完成。", "ファームウェアと外部アセットのインストールが完了しました。");
        add(map, "Firmware write complete. The radio should reboot.", "Firmware geschrieben. Das Funkgerät sollte neu starten.", "固件写入完成。对讲机应会重启。", "ファームウェアの書き込みが完了しました。無線機が再起動します。");
        add(map, "Flash complete", "Schreiben abgeschlossen", "刷写完成", "書き込み完了");
        add(map, "Radio detection failed", "Funkgerät-Erkennung fehlgeschlagen", "对讲机检测失败", "無線機の検出に失敗しました");
        add(map, "Flashing failed; keep the radio powered and review the error.", "Schreiben fehlgeschlagen; Funkgerät eingeschaltet lassen und Fehler prüfen.", "刷写失败；请保持对讲机通电并查看错误信息。", "書き込みに失敗しました。無線機の電源を保ち、エラーを確認してください。");
        add(map, "Confirming bootloader handshake…", "Bootloader-Verbindung wird bestätigt…", "正在确认引导程序握手…", "ブートローダーとのハンドシェイクを確認中…");
        add(map, "Bootloader ready; writing firmware pages…", "Bootloader bereit; Firmware-Seiten werden geschrieben…", "引导程序已就绪；正在写入固件页…", "ブートローダーの準備完了。ファームウェアページを書き込み中…");
        add(map, "Writing page %d of %d", "Schreibe Seite %d von %d", "正在写入第 %d / %d 页", "%d / %d ページを書き込み中");
        add(map, "Waiting for the new firmware to start before installing assets…", "Warte, bis die neue Firmware für die Asset-Installation gestartet ist…", "正在等待新固件启动后安装资源…", "アセットをインストールするため、新しいファームウェアの起動を待機中…");
        add(map, "The matching external assets are already installed.", "Die passenden externen Assets sind bereits installiert.", "匹配的外部资源已安装。", "対応する外部アセットはすでにインストールされています。");
        add(map, "Erasing the running firmware slot's external asset zone…", "Externer Asset-Bereich des aktiven Firmware-Slots wird gelöscht…", "正在擦除当前固件槽的外部资源区域…", "実行中のファームウェアスロットの外部アセット領域を消去中…");
        add(map, "Writing external assets (%d of %d bytes)", "Schreibe externe Assets (%d von %d Bytes)", "正在写入外部资源（%d / %d 字节）", "外部アセットを書き込み中（%d / %d バイト）");
        add(map, "Validating the installed asset pack…", "Installiertes Asset-Paket wird geprüft…", "正在验证已安装的资源包…", "インストール済みアセットパックを検証中…");
        add(map, "Firmware and external assets installed.", "Firmware und externe Assets installiert.", "固件和外部资源已安装。", "ファームウェアと外部アセットをインストールしました。");
        add(map, "Connected to the new firmware; checking its asset support…", "Mit der neuen Firmware verbunden; Asset-Unterstützung wird geprüft…", "已连接到新固件；正在检查资源支持…", "新しいファームウェアに接続しました。アセット対応を確認中…");
        add(map, "Waiting for the radio to reboot into the new firmware…", "Warte auf Neustart des Funkgeräts mit der neuen Firmware…", "正在等待对讲机重启并启动新固件…", "無線機が再起動して新しいファームウェアを起動するのを待機中…");
        add(map, "Waiting for the radio to reboot into the new firmware… If it remains in bootloader, power-cycle it now and keep the cable connected.",
                "Warte auf Neustart des Funkgeräts mit der neuen Firmware… Falls es im Bootloader bleibt, jetzt aus- und wieder einschalten und das Kabel angeschlossen lassen.",
                "正在等待对讲机重启并启动新固件…如果仍停留在引导程序，请现在重新开关机并保持连接线连接。",
                "無線機が再起動して新しいファームウェアを起動するのを待機中…ブートローダーのままの場合は、ケーブルを接続したまま電源を入れ直してください。");
        add(map, "No bootloader response. Check the COM port and put the radio into its firmware-update mode.", "Keine Bootloader-Antwort. COM-Anschluss prüfen und Funkgerät in den Firmware-Update-Modus versetzen.", "引导程序无响应。请检查 COM 端口并将对讲机置于固件更新模式。", "ブートローダーから応答がありません。COMポートを確認し、無線機をファームウェア更新モードにしてください。");
        add(map, "Selected model does not match the detected bootloader. No firmware was written.", "Ausgewähltes Modell stimmt nicht mit dem erkannten Bootloader überein. Es wurde keine Firmware geschrieben.", "所选型号与检测到的引导程序不匹配。未写入固件。", "選択したモデルが検出されたブートローダーと一致しません。ファームウェアは書き込まれていません。");
        add(map, "Unsupported bootloader version %s. Flashing is blocked.", "Nicht unterstützte Bootloader-Version %s. Schreiben wurde blockiert.", "不支持的引导程序版本 %s，已阻止刷写。", "未対応のブートローダーバージョン %s です。書き込みを中止しました。");
        add(map, "Firmware flash failed", "Firmware-Schreiben fehlgeschlagen", "固件刷写失败", "ファームウェア書き込みに失敗しました");
        add(map, "Choose a firmware project first.", "Zuerst ein Firmware-Projekt auswählen.", "请先选择固件项目。", "先にファームウェアプロジェクトを選択してください。");
        add(map, "Select a radio model or detect the radio first.", "Funkgerätemodell auswählen oder Funkgerät zuerst erkennen.", "请先选择对讲机型号或检测对讲机。", "無線機モデルを選択するか、先に無線機を検出してください。");
        add(map, "The selected model does not match the detected radio.", "Das ausgewählte Modell stimmt nicht mit dem erkannten Funkgerät überein.", "所选型号与检测到的对讲机不匹配。", "選択したモデルが検出された無線機と一致しません。");
        add(map, "This firmware project does not support the selected radio family.", "Dieses Firmware-Projekt unterstützt die ausgewählte Funkgerätefamilie nicht.", "此固件项目不支持所选对讲机系列。", "このファームウェアプロジェクトは選択した無線機シリーズに対応していません。");
        add(map, "Download and validate the selected preset release.", "Ausgewählte Voreinstellung herunterladen und prüfen.", "下载并验证所选预设版本。", "選択したプリセットのリリースをダウンロードして検証します。");
        add(map, "Select a radio model or detect the radio before downloading a firmware preset.", "Vor dem Herunterladen einer Firmware-Voreinstellung Modell auswählen oder Funkgerät erkennen.", "下载固件预设前，请选择对讲机型号或检测对讲机。", "ファームウェアプリセットをダウンロードする前に、モデルを選ぶか無線機を検出してください。");
        add(map, "Confirm that this firmware is intended for the detected model.", "Bestätigen, dass diese Firmware für das erkannte Modell bestimmt ist.", "请确认此固件适用于检测到的型号。", "このファームウェアが検出されたモデル向けであることを確認してください。");
        add(map, "Language changed. The new language is now active.", "Sprache geändert. Die neue Sprache ist jetzt aktiv.", "语言已更改，现已生效。", "言語を変更しました。新しい言語が有効です。");
        add(map, "Connecting to radio screen stream…", "Verbindung zum Funkgerät-Bildschirmstream…", "正在连接对讲机屏幕流…", "無線機の画面ストリームに接続中…");
        add(map, "<html>Requires screen streaming enabled in the radio firmware. UV-K5 V1/V2: F4HWN screenshot feature; UV-K5 V3: K5Viewer feature. Key, audio, and screen controls require compatible firmware; PC audio needs the USB-audio command support.</html>",
                "<html>Die Firmware muss Bildschirmstreaming unterstützen. UV-K5 V1/V2: F4HWN-Screenshotfunktion; UV-K5 V3: K5Viewer-Funktion. Tasten-, Audio- und Bildschirmsteuerung benötigen kompatible Firmware; PC-Audio benötigt USB-Audiobefehle.</html>",
                "<html>需要对讲机固件支持屏幕串流。UV-K5 V1/V2：F4HWN 截图功能；UV-K5 V3：K5Viewer 功能。按键、音频和屏幕控制需要兼容固件；PC 音频需要 USB 音频命令支持。</html>",
                "<html>無線機のファームウェアで画面ストリーミングを有効にしてください。UV-K5 V1/V2：F4HWNスクリーンショット機能、UV-K5 V3：K5Viewer機能。キー・音声・画面操作には対応ファームウェアが必要です。PC音声にはUSB音声コマンドが必要です。</html>");
        add(map, "Save PNG…", "PNG speichern…", "保存 PNG…", "PNGを保存…");
        add(map, "Radio sound", "Funkgerät-Lautsprecher", "对讲机扬声器", "無線機の音声");
        add(map, "PC", "PC", "电脑", "PC");
        add(map, "PTT", "PTT", "PTT", "PTT");
        add(map, "TEST", "TEST", "测试", "テスト");
        add(map, "MENU", "MENÜ", "菜单", "メニュー");
        add(map, "EXIT", "ENDE", "退出", "終了");
        add(map, "SIDE1", "SEITE 1", "侧键 1", "サイド1");
        add(map, "SIDE2", "SEITE 2", "侧键 2", "サイド2");
        add(map, "Band ..7", "Band ..7", "波段 ..7", "バンド ..7");
        add(map, "A/B abc", "A/B abc", "A/B abc", "A/B abc");
        add(map, "V/M def", "V/M def", "V/M def", "V/M def");
        add(map, "Scan", "Suchlauf", "扫描", "スキャン");
        add(map, "FC ghi", "FC ghi", "FC ghi", "FC ghi");
        add(map, "WX jkl", "WX jkl", "WX jkl", "WX jkl");
        add(map, "H/L mno", "H/L mno", "H/L mno", "H/L mno");
        add(map, "FM", "FM", "FM", "FM");
        add(map, "VOX pqrs", "VOX pqrs", "VOX pqrs", "VOX pqrs");
        add(map, "R tuv", "R tuv", "R tuv", "R tuv");
        add(map, "Call wxyz", "Ruf wxyz", "呼叫 wxyz", "コール wxyz");
        add(map, "↑ F", "↑ F", "↑ F", "↑ F");
        add(map, "Play radio audio through the radio speaker.", "Funk-Audio über den Lautsprecher des Funkgeräts wiedergeben.", "通过对讲机扬声器播放无线音频。", "無線機のスピーカーから音声を再生します。");
        add(map, "Stream radio audio over USB and play it on this computer.", "Funk-Audio über USB streamen und auf diesem Computer wiedergeben.", "通过 USB 串流无线音频并在此电脑播放。", "USB経由で無線音声をストリーミングし、このPCで再生します。");
        add(map, "Experimental: sends one short PTT command on click. CECHWN ignores it; other firmware may transmit without automatic release.", "Experimentell: Klick sendet einen kurzen PTT-Befehl. CECHWN ignoriert ihn; andere Firmware kann ohne automatische Freigabe senden.", "实验功能：点击发送一次短 PTT 命令。CECHWN 会忽略此命令；其他固件可能发射且不会自动解除发射。", "実験機能：クリックで短いPTTコマンドを1回送信します。CECHWNは無視しますが、他のファームウェアでは送信状態が自動解除されない場合があります。");
        add(map, "Click for a short press; hold for a long press. Requires compatible K5Viewer firmware.", "Klick für kurzen Tastendruck, halten für langen Tastendruck. Kompatible K5Viewer-Firmware erforderlich.", "点击为短按，按住为长按。需要兼容的 K5Viewer 固件。", "クリックで短押し、長押しで長押し操作。対応するK5Viewerファームウェアが必要です。");
        add(map, "PTT test command sent; radio acceptance is not confirmed.", "PTT-Testbefehl gesendet; Annahme durch das Funkgerät ist nicht bestätigt.", "PTT 测试命令已发送；无法确认对讲机是否接受。", "PTTテストコマンドを送信しました。無線機が受信したかは確認できません。");
        add(map, "Live screen from %s", "Live-Bildschirm von %s", "%s 的实时屏幕", "%s のライブ画面");
        add(map, "No screen data yet. Check the cable and firmware feature noted below.", "Noch keine Bildschirmdaten. Kabel und unten genannte Firmware-Funktion prüfen.", "尚无屏幕数据。请检查连接线和下方说明的固件功能。", "画面データがまだありません。ケーブルと下記のファームウェア機能を確認してください。");
        add(map, "Quansheng Screen Mirror", "Quansheng-Bildschirmspiegelung", "Quansheng 屏幕镜像", "Quansheng 画面ミラーリング");
        add(map, "Quansheng Screen Mirror — Waiting", "Quansheng-Bildschirmspiegelung — Warte", "Quansheng 屏幕镜像 — 等待中", "Quansheng 画面ミラーリング — 待機中");
        add(map, "Quansheng Screen Mirror — Connection error", "Quansheng-Bildschirmspiegelung — Verbindungsfehler", "Quansheng 屏幕镜像 — 连接错误", "Quansheng 画面ミラーリング — 接続エラー");
        add(map, "Quansheng Screen Mirror — %d FPS", "Quansheng-Bildschirmspiegelung — %d FPS", "Quansheng 屏幕镜像 — %d FPS", "Quansheng 画面ミラーリング — %d FPS");
        add(map, "Save radio screen as PNG", "Funkgerät-Bildschirm als PNG speichern", "将对讲机屏幕保存为 PNG", "無線機の画面をPNGで保存");
        add(map, "PNG images (*.png)", "PNG-Bilder (*.png)", "PNG 图片 (*.png)", "PNG画像 (*.png)");
        add(map, "Experimental PTT test", "Experimenteller PTT-Test", "实验性 PTT 测试", "実験的PTTテスト");
        add(map, "Screenshot saved.", "Screenshot gespeichert.", "截图已保存。", "スクリーンショットを保存しました。");
        add(map, "Could not save screenshot: %s", "Screenshot konnte nicht gespeichert werden: %s", "无法保存截图：%s", "スクリーンショットを保存できませんでした：%s");
        add(map, "Connected to %s; waiting for screen data…", "Mit %s verbunden; warte auf Bildschirmdaten…", "已连接到 %s；正在等待屏幕数据…", "%s に接続しました。画面データを待機中…");
        add(map, "PC audio selected; waiting for audio from compatible firmware.", "PC-Audio ausgewählt; warte auf Audio von kompatibler Firmware.", "已选择电脑音频；正在等待兼容固件的音频流。", "PC音声を選択しました。対応ファームウェアからの音声を待機中です。");
        add(map, "Radio speaker audio selected.", "Funkgerät-Lautsprecher ausgewählt.", "已选择对讲机扬声器音频。", "無線機スピーカー音声を選択しました。");
        add(map, "Could not start PC audio: %s", "PC-Audio konnte nicht gestartet werden: %s", "无法启动电脑音频：%s", "PC音声を開始できませんでした：%s");
        add(map, "PC audio output stopped: %s", "PC-Audioausgabe angehalten: %s", "电脑音频输出已停止：%s", "PC音声出力が停止しました：%s");
        add(map, " Radio speaker audio restored.", " Lautsprecher-Audio des Funkgeräts wiederhergestellt.", " 已恢复对讲机扬声器音频。", " 無線機スピーカー音声を復元しました。");
        add(map, "Screen mirror failed: %s", "Bildschirmspiegelung fehlgeschlagen: %s", "屏幕镜像失败：%s", "画面ミラーリングに失敗しました：%s");
        return Map.copyOf(map);
    }

    private static void add(Map<String, String[]> map, String english, String german,
                            String chinese, String japanese) {
        map.put(english, new String[]{english, german, chinese, japanese});
    }
}
