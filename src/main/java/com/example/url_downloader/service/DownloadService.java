package com.example.url_downloader.service;

import com.example.url_downloader.config.DownloadConfig;
import com.example.url_downloader.model.DownloadResult;
import com.example.url_downloader.exception.RetryableDownloadException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.retry.RetryCallback;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.retry.policy.SimpleRetryPolicy;
import org.springframework.retry.backoff.FixedBackOffPolicy;
import org.springframework.stereotype.Service;

import java.net.URI;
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
import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.io.IOException;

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
        logger.info("Starting download process for {} URLs with max {} concurrent downloads (using Virtual Threads)",
                config.urls().size(), config.maxConcurrentDownloads());

        // Create output directory if it doesn't exist
        createOutputDirectory(config.outputDirectory());

        // Use Semaphore to control concurrency with Virtual Threads
        Semaphore semaphore = new Semaphore(config.maxConcurrentDownloads());

        // Submit all downloads as CompletableFutures using Virtual Threads
        List<CompletableFuture<DownloadResult>> futures = config.urls().stream()
                .map(url -> CompletableFuture
                        .supplyAsync(() -> downloadSingleUrlWithSemaphore(url, config, semaphore),
                                    Executors.newVirtualThreadPerTaskExecutor())
                        .orTimeout(config.maxDownloadTimeSeconds(), java.util.concurrent.TimeUnit.SECONDS)
                        .exceptionally(throwable -> {
                            // Handle timeout and other exceptions by converting them to failed DownloadResult
                            String errorMessage;
                            if (throwable instanceof java.util.concurrent.TimeoutException) {
                                errorMessage = "Download timed out after " + config.maxDownloadTimeSeconds() + " seconds";
                            } else {
                                errorMessage = "Download failed: " + throwable.getMessage();
                            }
                            return DownloadResult.failure(url, errorMessage, config.maxDownloadTimeSeconds() * 1000L);
                        }))
                .toList();

        // Combine all futures into a single result
        return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .thenApply(ignored -> futures.stream()
                        .map(CompletableFuture::join)
                        .toList());
    }

    private DownloadResult downloadSingleUrlWithSemaphore(String urlString, DownloadConfig config, Semaphore semaphore) {
        try {
            semaphore.acquire(); // Acquire permit for concurrency control
            return downloadSingleUrl(urlString, config);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return DownloadResult.failure(urlString, "Download interrupted", System.currentTimeMillis());
        } finally {
            semaphore.release(); // Always release the permit
        }
    }

    private DownloadResult downloadSingleUrl(String urlString, DownloadConfig config) {
        long startTime = System.currentTimeMillis();
        try {
            return downloadWithRetry(urlString, config, startTime);
        } catch (Exception e) {
            long duration = System.currentTimeMillis() - startTime;
            String errorMsg = "Download failed after all retry attempts: " + e.getMessage();
            logger.error("Failed to download {}: {}", urlString, errorMsg);
            return DownloadResult.failure(urlString, errorMsg, duration);
        }
    }

    private DownloadResult downloadWithRetry(String urlString, DownloadConfig config, long startTime) {
        // Configure retry template
        RetryTemplate retryTemplate = new RetryTemplate();

        // Set retry policy with config values
        Map<Class<? extends Throwable>, Boolean> retryableExceptions = new HashMap<>();
        retryableExceptions.put(RetryableDownloadException.class, true);
        retryableExceptions.put(HttpTimeoutException.class, true);
        retryableExceptions.put(ConnectException.class, true);
        retryableExceptions.put(IOException.class, true);
        retryTemplate.setRetryPolicy(new SimpleRetryPolicy(config.retryAttempts(), retryableExceptions));

        // Set backoff policy with config values
        FixedBackOffPolicy backOffPolicy = new FixedBackOffPolicy();
        backOffPolicy.setBackOffPeriod(config.retryDelaySeconds() * 1000L); // Convert to milliseconds
        retryTemplate.setBackOffPolicy(backOffPolicy);

        try {
            return retryTemplate.execute(context -> {
                logger.info("Download attempt {} for: {}",
                        context.getRetryCount() + 1, urlString);
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(urlString))
                        .header("User-Agent", "URLDownloader/1.0")
                        .timeout(Duration.ofSeconds(config.readTimeoutSeconds()))
                        .GET()
                        .build();
                Path tempFile = null;
                try {
                    tempFile = Files.createTempFile(Paths.get(config.outputDirectory()), "download-", ".tmp");
                    HttpResponse<Path> response = httpClient.send(request, HttpResponse.BodyHandlers.ofFile(tempFile));
                    if (response.statusCode() >= 200 && response.statusCode() < 300) {
                        URL url = URI.create(urlString).toURL();
                        String finalExtension = getExtensionFromContentType(response.headers().firstValue("content-type").orElse(null));
                        String newFileName = generateFileName(url, finalExtension);
                        Path newOutputPath = Paths.get(config.outputDirectory(), newFileName);
                        Files.move(tempFile, newOutputPath);
                        long duration = System.currentTimeMillis() - startTime;
                        long fileSize = Files.size(newOutputPath);
                        DownloadResult result = DownloadResult.success(urlString, newFileName, fileSize, duration);
                        logDownloadResult(result);
                        return result;
                    } else if (shouldRetry(response.statusCode())) {
                        logger.warn("Download attempt {} failed for {}: HTTP {}. Will retry...",
                                context.getRetryCount() + 1, urlString, response.statusCode());
                        throw new RetryableDownloadException("HTTP " + response.statusCode() + ": " + response.uri());
                    } else {
                        logger.error("Non-retryable HTTP error for {}: {}", urlString, response.statusCode());
                        throw new RuntimeException("HTTP " + response.statusCode() + ": " + response.uri());
                    }
                } catch (Exception ex) {
                    // Clean up temp file if it was created
                    if (tempFile != null && Files.exists(tempFile)) {
                        try { Files.delete(tempFile); } catch (Exception ignore) {}
                    }
                    logger.error("Exception during download for {}: {}", urlString, ex);
                    throw ex;
                }
            });
        } catch (Exception e) {
            long duration = System.currentTimeMillis() - startTime;
            String errorMsg = "Download failed after " + config.retryAttempts() + " attempts: " + e.getMessage();
            logger.error("All retry attempts failed for {}: {}", urlString, errorMsg, e);
            return DownloadResult.failure(urlString, errorMsg, duration);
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

    private boolean shouldRetry(int statusCode) {
        // Retry on server errors (5xx) and some client errors
        return statusCode >= 500 || statusCode == 429 || statusCode == 408;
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
