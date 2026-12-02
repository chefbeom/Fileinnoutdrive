package com.example.WaffleBear.file.service;

import com.example.WaffleBear.file.crypto.VaultFileCryptoService;
import com.example.WaffleBear.file.model.FileInfo;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
final class VaultThumbnailLoopbackServer {

    private static final SecureRandom EPHEMERAL_RANDOM = new SecureRandom();
    private static final AtomicInteger LOOPBACK_THREAD_COUNTER = new AtomicInteger(1);
    private static final ExecutorService LOOPBACK_HTTP_EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "vault-thumb-loopback-" + LOOPBACK_THREAD_COUNTER.getAndIncrement());
        thread.setDaemon(true);
        return thread;
    });

    private VaultThumbnailLoopbackServer() {
    }

    static byte[] createThumbnailFromEncryptedVideo(
            FileInfo file,
            String extension,
            VaultFileCryptoService vaultFileCryptoService,
            VideoThumbnailService videoThumbnailService
    ) throws IOException {
        long plainSize = Math.max(0L, file.getFileSize() == null ? 0L : file.getFileSize());
        if (plainSize == 0L) {
            return new byte[0];
        }

        byte[] tokenBytes = new byte[24];
        EPHEMERAL_RANDOM.nextBytes(tokenBytes);
        String expectedPath = "/" + Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes) + "." + extension;

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 16);
        server.setExecutor(LOOPBACK_HTTP_EXECUTOR);
        server.createContext(
                expectedPath,
                exchange -> handleLoopbackVideoRange(exchange, expectedPath, file, plainSize, vaultFileCryptoService)
        );
        server.start();
        try {
            int port = server.getAddress().getPort();
            String sourceUrl = "http://127.0.0.1:" + port + expectedPath;
            return videoThumbnailService.createThumbnailFromSource(sourceUrl);
        } finally {
            server.stop(0);
        }
    }

    private static void handleLoopbackVideoRange(
            HttpExchange exchange,
            String expectedPath,
            FileInfo file,
            long plainSize,
            VaultFileCryptoService vaultFileCryptoService
    ) throws IOException {
        try {
            exchange.getResponseHeaders().set("Connection", "close");
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI() != null ? exchange.getRequestURI().getPath() : "";
            if (!expectedPath.equals(path) || (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method))) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }

            long start = 0L;
            long end = plainSize - 1L;
            int statusCode = 200;
            String rangeHeader = exchange.getRequestHeaders().getFirst("Range");
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                String spec = rangeHeader.substring("bytes=".length()).split(",", 2)[0].trim();
                int dash = spec.indexOf('-');
                if (dash >= 0) {
                    String startStr = spec.substring(0, dash).trim();
                    String endStr = spec.substring(dash + 1).trim();
                    try {
                        if (startStr.isEmpty() && !endStr.isEmpty()) {
                            long suffix = Long.parseLong(endStr);
                            start = Math.max(0L, plainSize - suffix);
                            end = plainSize - 1L;
                        } else if (!startStr.isEmpty()) {
                            start = Long.parseLong(startStr);
                            end = endStr.isEmpty()
                                    ? (plainSize - 1L)
                                    : Math.min(plainSize - 1L, Long.parseLong(endStr));
                        }
                        if (start < 0L || end < start || start >= plainSize) {
                            exchange.getResponseHeaders().set("Content-Range", "bytes */" + plainSize);
                            exchange.sendResponseHeaders(416, -1);
                            return;
                        }
                        statusCode = 206;
                    } catch (NumberFormatException ignored) {
                        statusCode = 200;
                        start = 0L;
                        end = plainSize - 1L;
                    }
                }
            }

            long length = end - start + 1L;
            exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
            if (statusCode == 206) {
                exchange.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + plainSize);
            }
            if ("HEAD".equalsIgnoreCase(method)) {
                exchange.getResponseHeaders().set("Content-Length", String.valueOf(length));
                exchange.sendResponseHeaders(statusCode, -1);
                return;
            }

            exchange.sendResponseHeaders(statusCode, length);
            try (OutputStream out = exchange.getResponseBody()) {
                vaultFileCryptoService.streamDecryptedRange(file, start, end, out);
            } catch (IOException ioException) {
                if (!isExpectedLoopbackClientAbort(ioException)) {
                    log.warn(
                            "Loopback encrypted video stream failed fileIdx={} range={}-{}: {}",
                            file.getIdx(),
                            start,
                            end,
                            ioException.getMessage()
                    );
                }
            } catch (RuntimeException runtimeException) {
                log.warn(
                        "Loopback encrypted video stream error fileIdx={} range={}-{}: {}",
                        file.getIdx(),
                        start,
                        end,
                        runtimeException.getMessage()
                );
            }
        } finally {
            exchange.close();
        }
    }

    private static boolean isExpectedLoopbackClientAbort(Throwable throwable) {
        Throwable cursor = throwable;
        while (cursor != null) {
            String message = cursor.getMessage();
            if (message != null && (message.contains("Broken pipe")
                    || message.contains("Connection reset")
                    || message.contains("stream is closed")
                    || message.contains("insufficient bytes written to stream"))) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }
}
