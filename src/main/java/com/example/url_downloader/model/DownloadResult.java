package com.example.url_downloader.model;

import java.time.LocalDateTime;

public record DownloadResult(
        String url,
        String fileName,
        long fileSizeBytes,
        long durationMillis,
        LocalDateTime completionTime,
        boolean success,
        String errorMessage
) {
    // For successful downloads
    public static DownloadResult success(String url, String fileName, long fileSizeBytes, long durationMillis) {
        return new DownloadResult(url, fileName, fileSizeBytes, durationMillis,
                LocalDateTime.now(), true, null);
    }

    // For failed downloads
    public static DownloadResult failure(String url, String errorMessage, long durationMillis) {
        return new DownloadResult(url, null, 0, durationMillis,
                LocalDateTime.now(), false, errorMessage);
    }


    public String getDisplaySize() {
        if (fileSizeBytes == 0) return "0 bytes";
        if (fileSizeBytes < 1024) return fileSizeBytes + " bytes";
        if (fileSizeBytes < 1024 * 1024) return String.format("%.1f KB", fileSizeBytes / 1024.0);
        return String.format("%.1f MB", fileSizeBytes / (1024.0 * 1024.0));
    }

    public String getDisplayDuration() {
        if (durationMillis < 1000) return durationMillis + "ms";
        return String.format("%.2fs", durationMillis / 1000.0);
    }
}
