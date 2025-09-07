package com.example.url_downloader.config;

import com.example.url_downloader.service.DownloadService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.url_downloader.model.DownloadResult;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.List;
import java.util.Set;

@Component
@Profile("!test")
public class UrlDownloaderCommandLineRunner implements CommandLineRunner {
    private static final Logger logger = LoggerFactory.getLogger(UrlDownloaderCommandLineRunner.class);

    @Autowired
    private DownloadService downloadService;

    @Autowired
    private Validator validator;

    @Autowired
    private ObjectMapper objectMapper;

    @Override
    public void run(String... args) throws Exception {
        if (args.length != 1) {
            logger.error("Usage: java -jar url-downloader.jar <config-file.json>");
            System.exit(1);
            return;
        }

        String configFilePath = args[0];
        logger.info("Starting URL Downloader with config: {}", configFilePath);

        // Load and validate configuration - let exceptions bubble up to Spring Boot
        DownloadConfig config = loadAndValidateConfig(configFilePath);

        // Start downloads
        long totalStartTime = System.currentTimeMillis();
        List<DownloadResult> results = downloadService.downloadUrls(config).get();
        long totalDuration = System.currentTimeMillis() - totalStartTime;

        // Print summary
        printSummary(results, totalDuration);
    }

    private DownloadConfig loadAndValidateConfig(String configFilePath) throws Exception {
        File configFile = new File(configFilePath);
        if (!configFile.exists()) {
            throw new IllegalArgumentException("Configuration file not found: " + configFilePath);
        }

        DownloadConfig config = objectMapper.readValue(configFile, DownloadConfig.class);

        // Validate configuration
        Set<ConstraintViolation<DownloadConfig>> violations = validator.validate(config);
        if (!violations.isEmpty()) {
            StringBuilder sb = new StringBuilder("Configuration validation errors:\n");
            for (ConstraintViolation<DownloadConfig> violation : violations) {
                sb.append("- ").append(violation.getPropertyPath()).append(": ").append(violation.getMessage()).append("\n");
            }
            throw new IllegalArgumentException(sb.toString());
        }

        logger.info("Configuration loaded successfully: {} URLs, max {} concurrent downloads, output: {}",
                config.urls().size(), config.maxConcurrentDownloads(), config.outputDirectory());

        return config;
    }

    private void printSummary(List<DownloadResult> results, long totalDuration) {
        long successCount = results.stream().mapToLong(r -> r.success() ? 1 : 0).sum();
        long failureCount = results.size() - successCount;
        long totalBytes = results.stream().mapToLong(com.example.url_downloader.model.DownloadResult::fileSizeBytes).sum();

        logger.info("=" .repeat(80));
        logger.info("DOWNLOAD SUMMARY");
        logger.info("=" .repeat(80));
        logger.info("Total URLs: {}", results.size());
        logger.info("Successful: {}", successCount);
        logger.info("Failed: {}", failureCount);
        logger.info("Total bytes downloaded: {} bytes ({} MB)", totalBytes, totalBytes / 1024 / 1024);
        logger.info("Total wall-clock time: {} ms ({} seconds)", totalDuration, totalDuration / 1000.0);

        if (successCount > 0) {
            double avgDownloadTime = results.stream()
                    .filter(com.example.url_downloader.model.DownloadResult::success)
                    .mapToLong(com.example.url_downloader.model.DownloadResult::durationMillis)
                    .average()
                    .orElse(0.0);
            logger.info("Average download time: {} ms", String.format("%.2f", avgDownloadTime));
        }

        logger.info("=" .repeat(80));
    }
}
