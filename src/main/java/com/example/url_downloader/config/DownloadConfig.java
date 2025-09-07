package com.example.url_downloader.config;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record DownloadConfig(
        @NotEmpty
        @JsonProperty("urls")
        List<String> urls,

        @Min(1)
        @JsonProperty("max_download_time_seconds")
        int maxDownloadTimeSeconds,

        @NotNull
        @JsonProperty("output_directory")
        String outputDirectory,

        @Min(1)
        @JsonProperty("max_concurrent_downloads")
        int maxConcurrentDownloads,

        @Min(1)
        @JsonProperty("read_timeout_seconds")
        int readTimeoutSeconds,

        @JsonProperty("retry_attempts")
        int retryAttempts,

        @JsonProperty("retry_delay_seconds")
        int retryDelaySeconds
) {

}
