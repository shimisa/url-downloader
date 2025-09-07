package com.example.url_downloader.exception;

/**
 * Exception thrown for download failures that should be retried
 */
public class RetryableDownloadException extends Exception {
    public RetryableDownloadException(String message) {
        super(message);
    }

    public RetryableDownloadException(String message, Throwable cause) {
        super(message, cause);
    }
}
