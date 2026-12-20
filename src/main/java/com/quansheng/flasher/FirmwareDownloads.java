package com.quansheng.flasher;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.function.BiConsumer;

public final class FirmwareDownloads {
    private static final long MAX_DOWNLOAD_BYTES = 2L * 1024 * 1024;
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private FirmwareDownloads() {
    }

    public static Path download(URI uri, Path destination, long expectedSize, String expectedDigest,
                                BiConsumer<Integer, String> progress)
            throws IOException, InterruptedException {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            throw new IOException("Only HTTPS firmware downloads are allowed.");
        }
        if (expectedSize > MAX_DOWNLOAD_BYTES) {
            throw new IOException("Download rejected: firmware file exceeds 2 MB.");
        }
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", "QuanshengFirmwareFlasher/1.0")
                .GET()
                .build();
        HttpResponse<InputStream> response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream responseBody = response.body()) {
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IOException("Download failed with HTTP status " + response.statusCode() + ".");
            }
            if (!"https".equalsIgnoreCase(response.uri().getScheme())) {
                throw new IOException("Download refused after an HTTPS-to-HTTP redirect.");
            }
            long contentLength = response.headers().firstValueAsLong("Content-Length").orElse(-1);
            if (contentLength > MAX_DOWNLOAD_BYTES) {
                throw new IOException("Download rejected: firmware file exceeds 2 MB.");
            }
            if (expectedSize > 0 && contentLength > 0 && contentLength != expectedSize) {
                throw new IOException("Download size does not match the published GitHub release metadata.");
            }

            Path parent = destination.toAbsolutePath().getParent();
            String prefix = "." + destination.getFileName();
            if (prefix.length() < 3) {
                prefix = ".fw";
            }
            Path temporary = Files.createTempFile(parent, prefix, ".download");
            try {
                MessageDigest sha256 = sha256();
                long received = 0;
                try (DigestInputStream input = new DigestInputStream(responseBody, sha256);
                     OutputStream output = Files.newOutputStream(temporary)) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        received += count;
                        if (received > MAX_DOWNLOAD_BYTES) {
                            throw new IOException("Download rejected: firmware file exceeds 2 MB.");
                        }
                        output.write(buffer, 0, count);
                        int percentage = contentLength > 0
                                ? (int) Math.min(100, received * 100 / contentLength) : 0;
                        progress.accept(percentage, "Downloaded " + received +
                                (contentLength > 0 ? " of " + contentLength : "") + " bytes");
                    }
                }
                if (expectedSize > 0 && received != expectedSize) {
                    throw new IOException("Downloaded file size does not match the published release metadata.");
                }
                verifyDigest(expectedDigest, sha256.digest());
                try {
                    Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
        return destination;
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException("SHA-256 is unavailable in this Java runtime.", unavailable);
        }
    }

    private static void verifyDigest(String expectedDigest, byte[] actualDigest) throws IOException {
        if (expectedDigest == null || expectedDigest.isBlank()) {
            return;
        }
        String[] parts = expectedDigest.split(":", 2);
        if (parts.length != 2 || !"sha256".equalsIgnoreCase(parts[0]) ||
                !HexFormat.of().formatHex(actualDigest).equalsIgnoreCase(parts[1])) {
            throw new IOException("Downloaded file SHA-256 does not match the GitHub release metadata.");
        }
    }
}
