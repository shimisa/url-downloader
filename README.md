# URL Downloader

A robust Spring Boot application designed to download multiple URLs concurrently with configurable retry mechanisms, timeouts, and parallel download controls.

### Architecture Overview

The URL Downloader is built using Spring Boot with a focus on high performance and reliability through the use of Java's Virtual Threads. The application follows a clean, modular architecture:



### Key Components


1. **DownloadConfig**: A configuration record that defines download parameters including:
   - URLs to download
   - Maximum download time
   - Output directory
   - Concurrent download limits
   - Timeout settings
   - Retry attempts and delay

2. **DownloadService**: The core service responsible for:
   - Managing concurrent downloads using Virtual Threads
   - Handling HTTP requests and responses
   - Implementing retry logic for failed downloads
   - Saving downloaded content to the file system
   - Tracking download statistics

3. **UrlDownloaderCommandLineRunner**: Handles command-line interaction, config validation, and launching the download process.

4. **DownloadResult**: A model class that captures the result of each download operation (success/failure, metrics).

5. **RetryableDownloadException**: Custom exception used to trigger the retry mechanism for specific error conditions.

### Technical Features

- **Concurrency Control**: Uses Java Virtual Threads and Semaphores to limit parallel downloads efficiently
- **Retry Mechanism**: Implements intelligent retry logic with configurable attempts and delays
- **Timeout Management**: Configurable timeouts for both connection and read operations
- **Content Type Detection**: Automatically determines appropriate file extensions based on content type
- **Error Handling**: Detailed error reporting and graceful failure management
- **Performance Metrics**: Tracks download duration, file sizes, and success rates

## Usage

```
java -jar url-downloader.jar <config-file.json>
```

### Configuration File Format

```json
{
  "urls": [
    "https://example.com/file1",
    "https://example.com/file2"
  ],
  "max_download_time_seconds": 60,
  "output_directory": "./downloads",
  "max_concurrent_downloads": 5,
  "read_timeout_seconds": 30,
  "retry_attempts": 3,
  "retry_delay_seconds": 2
}
```

## Technology Stack

- **Java 24**: Utilizes the latest Java features including Virtual Threads
- **Spring Boot 3.5.5**: Modern application framework
- **Spring Retry**: For retry mechanisms
- **Java HTTP Client**: For network operations
- **Jackson**: For JSON processing
- **Jakarta Validation**: For configuration validation

## Performance Considerations

- Uses Virtual Threads to efficiently manage concurrent downloads without consuming excessive resources
- Implements backoff strategies to avoid overwhelming target servers
- Configurable concurrency limits to optimize performance based on available resources
- Automatic handling of connection failures and timeouts to maximize reliability

## Error Handling

- Implements retry logic for transient failures
- Detailed logging for troubleshooting
- Graceful handling of permanent failures with informative error messages
- Validates configuration 


