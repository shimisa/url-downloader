package com.example.url_downloader.service;

import com.example.url_downloader.config.DownloadConfig;
import com.example.url_downloader.model.DownloadResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.net.ConnectException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

@Service
public class DownloadService {
    private static final Logger logger = LoggerFactory.getLogger(DownloadService.class);

    private final HttpClient httpClient;

    public DownloadService() {
        // Create HttpClient optimized for virtual threads
        this.httpClient = HttpClient.newBuilder()
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public CompletableFuture<List<DownloadResult>> downloadUrls(DownloadConfig config) {
        logger.info("Starting download process for {} URLs with max {} concurrent downloads (using Virtual Threads, no retry)",
                config.urls().size(), config.maxConcurrentDownloads());

        createOutputDirectory(config.outputDirectory());
        Semaphore semaphore = new Semaphore(config.maxConcurrentDownloads());

        List<CompletableFuture<DownloadResult>> futures = config.urls().stream()
                .map(url -> {
                    if (!isValidUrl(url)) {
                        var res = DownloadResult.failure(url, "Invalid URL", 0);
                        logDownloadResult(res);
                        return CompletableFuture.completedFuture(res);
                    }
                    return downloadSingleUrlAsync(url, config, semaphore);

                }).toList();

        return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .thenApply(ignored -> futures.stream().map(CompletableFuture::join).toList());
    }

    private CompletableFuture<DownloadResult> downloadSingleUrlAsync(String urlString, DownloadConfig config, Semaphore semaphore) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                semaphore.acquire();
                return null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("Download interrupted");
            }
        }).thenCompose(ignored -> {
            long startTime = System.currentTimeMillis();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(urlString))
                    .header("User-Agent", "URLDownloader/1.0")
                    .timeout(Duration.ofSeconds(config.readTimeoutSeconds()))
                    .GET()
                    .build();
            Path tempFile;
            try {
                tempFile = Files.createTempFile(Paths.get(config.outputDirectory()), "download-", ".tmp");
            } catch (IOException e) {
                semaphore.release();
                return CompletableFuture.completedFuture(
                        DownloadResult.failure(urlString, "Failed to create temp file", 0));
            }
            CompletableFuture<HttpResponse<Path>> responseFuture =
                    httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofFile(tempFile));
            CompletableFuture<DownloadResult> resultFuture = responseFuture
                    .orTimeout(config.maxDownloadTimeSeconds(), java.util.concurrent.TimeUnit.SECONDS)
                    .thenApply(response -> {
                        try {
                            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                                URL url = URI.create(urlString).toURL();
                                String ext = getExtensionFromContentType(response.headers().firstValue("content-type").orElse(null));
                                String newFileName = generateFileName(url, ext);
                                Path newOutputPath = Paths.get(config.outputDirectory(), newFileName);
                                Files.move(tempFile, newOutputPath);
                                long duration = System.currentTimeMillis() - startTime;
                                long fileSize = Files.size(newOutputPath);
                                DownloadResult result = DownloadResult.success(urlString, newFileName, fileSize, duration);
                                logDownloadResult(result);
                                return result;
                            } else {
                                Files.deleteIfExists(tempFile);
                                DownloadResult result = DownloadResult.failure(urlString, "HTTP " + response.statusCode(), System.currentTimeMillis() - startTime);
                                logDownloadResult(result);
                                return result;
                            }
                        } catch (Exception ex) {
                            try { Files.deleteIfExists(tempFile); } catch (Exception ignore) {}
                            DownloadResult result = DownloadResult.failure(urlString, ex.getMessage(), System.currentTimeMillis() - startTime);
                            logDownloadResult(result);
                            return result;
                        }
                    })
                    .exceptionally(ex -> {
                        responseFuture.cancel(true); // Cancel HTTP request if timed out or failed
                        try { Files.deleteIfExists(tempFile); } catch (Exception ignore) {}
                        String msg = ex.getCause() instanceof java.util.concurrent.TimeoutException
                                ? "Download timed out after " + config.maxDownloadTimeSeconds() + " seconds"
                                : "Download failed: " + ex.getMessage();
                        DownloadResult result = DownloadResult.failure(urlString, msg, config.maxDownloadTimeSeconds() * 1000L);
                        logDownloadResult(result);
                        return result;
                    })
                    .whenComplete((r, t) -> semaphore.release());
            return resultFuture;
        });
    }

    private boolean isValidUrl(String s) {
        try {
            URI uri = new URI(s).normalize();
            String scheme = uri.getScheme();
            if (scheme == null) return false;
            if (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https")) return false;
            String host = uri.getHost();
            if (host == null || host.isBlank()) return false;
            return true;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private String getExtensionFromContentType(String contentType) {
        if (contentType == null) return ".html";
        String mainType = contentType.split(";")[0].trim().toLowerCase();
        return switch (mainType) {
            case "text/html" -> ".html";
            case "text/plain" -> ".txt";
            case "text/css" -> ".css";
            case "application/javascript", "text/javascript" -> ".js";
            case "application/json" -> ".json";
            case "application/xml", "text/xml" -> ".xml";
            case "application/pdf" -> ".pdf";
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/gif" -> ".gif";
            default -> ".html";
        };
    }


    private void createOutputDirectory(String outputDirectory) {
        try {
            Path path = Paths.get(outputDirectory);
            if (!Files.exists(path)) {
                Files.createDirectories(path);
                logger.info("Created output directory: {}", outputDirectory);
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed to create output directory: " + outputDirectory, e);
        }
    }

    private void logDownloadResult(DownloadResult result) {
        if (result.success()) {
            logger.info("COMPLETED [{}] {} -> {} ({})",
                    result.getDisplayDuration(),
                    result.url(),
                    result.fileName(),
                    result.getDisplaySize());
        } else {
            logger.error("FAILED [{}] {} -> {}",
                    result.getDisplayDuration(),
                    result.url(),
                    result.errorMessage());
        }
    }

    private String generateFileName(URL url, String extension) {
        String host = url.getHost();
        String path = url.getPath();
        String ext = extension != null ? extension : ".html";
        // If path is empty or just '/', generate a name
        if (path == null || path.isEmpty() || path.equals("/")) {
            return host + "-" + System.currentTimeMillis() + ext;
        }
        // Otherwise, use last segment of path
        String[] segments = path.split("/");
        String lastSegment = segments.length > 0 ? segments[segments.length - 1] : "";
        if (lastSegment.isEmpty()) {
            return host + "-" + System.currentTimeMillis() + ext;
        }
        // Remove query params if present
        int qIdx = lastSegment.indexOf('?');
        if (qIdx != -1) lastSegment = lastSegment.substring(0, qIdx);
        // Ensure extension
        if (!lastSegment.endsWith(ext)) {
            lastSegment += ext;
        }
        return host + "-" + System.currentTimeMillis() + ext;
    }
}
