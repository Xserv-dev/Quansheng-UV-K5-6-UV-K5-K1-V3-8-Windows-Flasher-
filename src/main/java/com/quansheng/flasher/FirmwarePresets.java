package com.quansheng.flasher;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

public final class FirmwarePresets {
    private static final long MAX_ASSET_SIZE = 2L * 1024 * 1024;
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final List<Preset> PRESETS = List.of(
            new Preset("F4HWN (UV-K5 V1/V2)", "armel/uv-k5-firmware-custom",
                    Set.of(DfuProtocol.Target.K5_LEGACY), false,
                    name -> name.startsWith("f4hwn.") && name.contains(".packed.") && name.endsWith(".bin"),
                    "Official F4HWN releases for the legacy UV-K5 V1/V2."),
            new Preset("Egzumer (UV-K5 V1/V2)", "egzumer/uv-k5-firmware-custom",
                    Set.of(DfuProtocol.Target.K5_LEGACY), false,
                    name -> name.startsWith("egzumer_") && name.endsWith(".packed.bin"),
                    "Egzumer packed firmware for the legacy UV-K5 family."),
            new Preset("VUURWERK (UV-K5 V1/V2)", "Tokeloshe/vuurwerk-firmware",
                    Set.of(DfuProtocol.Target.K5_LEGACY), false,
                    name -> name.startsWith("vuurwerk-") && name.endsWith(".packed.bin"),
                    "VUURWERK release built on Egzumer firmware for the legacy UV-K5."),
            new Preset("LOSEHU (UV-K5/K6)", "losehu/uv-k5-firmware-custom",
                    Set.of(DfuProtocol.Target.K5_LEGACY), false,
                    name -> name.startsWith("losehu") && name.endsWith(".bin"),
                    "LOSEHU release firmware for the UV-K5/K6 family. Check the release notes for variant details."),
            new Preset("F4HWN Fusion/Service (UV-K5 V3 / UV-K1)", "armel/uv-k1-k5v3-firmware-custom",
                    Set.of(DfuProtocol.Target.K5_V3, DfuProtocol.Target.K1), true,
                    name -> (name.startsWith("f4hwn.fusion.") || name.startsWith("f4hwn.service.")) &&
                            name.endsWith(".bin"),
                    "UV Studio package for modern radios; includes external assets and is not a direct-DFU image."),
            new Preset("CEC/F4HWN (UV-K5 V3 / UV-K1)", "Xserv-dev/UVK5-K1V3-FIRMWARE-CUSTOM-CEC-F4HWN",
                    Set.of(DfuProtocol.Target.K5_V3, DfuProtocol.Target.K1), true,
                    name -> name.equals("f4hwn.cechwn.bin"),
                    "CEC/F4HWN package for modern radios; use UV Studio to install its firmware and assets.")
    );

    private FirmwarePresets() {
    }

    public static List<Preset> all() {
        return PRESETS;
    }

    public static List<Asset> loadLatestAssets(Preset preset) throws IOException, InterruptedException {
        URI apiUri = URI.create("https://api.github.com/repos/" + preset.repository() + "/releases?per_page=10");
        HttpRequest request = HttpRequest.newBuilder(apiUri)
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "QuanshengFirmwareFlasher/1.0")
                .GET()
                .build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("GitHub release lookup failed with HTTP status " + response.statusCode() +
                    " for " + preset.repository() + ".");
        }
        if (!"https".equalsIgnoreCase(response.uri().getScheme()) ||
                !"api.github.com".equalsIgnoreCase(response.uri().getHost())) {
            throw new IOException("GitHub release lookup redirected to an unexpected host.");
        }

        JsonElement root;
        try {
            root = JsonParser.parseString(response.body());
        } catch (RuntimeException malformedJson) {
            throw new IOException("GitHub returned invalid release data for " + preset.repository() + ".",
                    malformedJson);
        }
        if (!root.isJsonArray()) {
            throw new IOException("GitHub returned an unexpected release response for " + preset.repository() + ".");
        }

        List<Asset> assets = new ArrayList<>();
        for (JsonElement releaseElement : root.getAsJsonArray()) {
            if (!releaseElement.isJsonObject()) {
                continue;
            }
            JsonObject release = releaseElement.getAsJsonObject();
            if (booleanValue(release, "draft") || booleanValue(release, "prerelease")) {
                continue;
            }
            String tag = stringValue(release, "tag_name");
            JsonElement releaseAssetsElement = release.get("assets");
            if (tag.isBlank() || releaseAssetsElement == null || !releaseAssetsElement.isJsonArray()) {
                continue;
            }
            for (JsonElement assetElement : releaseAssetsElement.getAsJsonArray()) {
                if (!assetElement.isJsonObject()) {
                    continue;
                }
                JsonObject asset = assetElement.getAsJsonObject();
                String name = stringValue(asset, "name");
                String url = stringValue(asset, "browser_download_url");
                long size = longValue(asset, "size", -1);
                if (!isGitHubReleaseUrl(url) || !isAllowedAsset(preset, name, size)) {
                    continue;
                }
                String digest = stringValue(asset, "digest");
                assets.add(new Asset(preset, tag, name, URI.create(url), size, digest));
            }
        }
        if (assets.isEmpty()) {
            throw new IOException("No supported .bin firmware assets were found in the latest releases for " +
                    preset.repository() + ".");
        }
        return List.copyOf(assets);
    }

    static boolean isAllowedAsset(Preset preset, String name, long size) {
        return size > 0 && size <= MAX_ASSET_SIZE &&
                preset.assetFilter().test(name.toLowerCase(java.util.Locale.ROOT));
    }

    private static boolean isGitHubReleaseUrl(String value) {
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) &&
                    "github.com".equalsIgnoreCase(uri.getHost()) &&
                    uri.getPath() != null && uri.getPath().contains("/releases/download/");
        } catch (IllegalArgumentException invalidUri) {
            return false;
        }
    }

    private static boolean booleanValue(JsonObject object, String property) {
        JsonElement value = object.get(property);
        return value != null && value.isJsonPrimitive() && value.getAsBoolean();
    }

    private static String stringValue(JsonObject object, String property) {
        JsonElement value = object.get(property);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    private static long longValue(JsonObject object, String property, long fallback) {
        JsonElement value = object.get(property);
        if (value == null || !value.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return value.getAsLong();
        } catch (NumberFormatException invalidNumber) {
            return fallback;
        }
    }

    public record Preset(String name, String repository, Set<DfuProtocol.Target> targets,
                         boolean requiresExternalFlasher, Predicate<String> assetFilter, String note) {
        @Override
        public String toString() {
            return name;
        }

        public boolean supports(DfuProtocol.Target target) {
            return target != null && targets.contains(target);
        }
    }

    public record Asset(Preset preset, String releaseTag, String name, URI downloadUri, long size, String digest) {
        @Override
        public String toString() {
            return releaseTag + " — " + name;
        }
    }
}
