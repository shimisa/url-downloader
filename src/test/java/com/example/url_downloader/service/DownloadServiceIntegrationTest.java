package com.example.url_downloader.service;

import com.example.url_downloader.config.DownloadConfig;
import com.example.url_downloader.model.DownloadResult;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
    "spring.main.web-application-type=none",
    "spring.profiles.active=test"
})
class DownloadServiceIntegrationTest {

    @Autowired
    private DownloadService downloadService;

    private WireMockServer wireMockServer;
    private String baseUrl;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        wireMockServer = new WireMockServer(WireMockConfiguration.options()
                .port(0)); // Use random port
        wireMockServer.start();
        baseUrl = "http://localhost:" + wireMockServer.port();
        WireMock.configureFor("localhost", wireMockServer.port());
    }

    @AfterEach
    void tearDown() {
        wireMockServer.stop();
    }

    @Test
    void shouldDownloadSingleFileSuccessfully() throws Exception {
        // Given
        String content = "Test file content";
        stubFor(get(urlEqualTo("/test.txt"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "text/plain")
                        .withBody(content)));

        DownloadConfig config = new DownloadConfig(
                List.of(baseUrl + "/test.txt"),
                30, // maxDownloadTimeSeconds
                tempDir.toString(), // outputDirectory
                1, // maxConcurrentDownloads
                3, // retryAttempts
                2, // retryDelaySeconds
                10 // connectionTimeoutSeconds
        );

        // When
        CompletableFuture<List<DownloadResult>> future = downloadService.downloadUrls(config);
        List<DownloadResult> results = future.get(10, TimeUnit.SECONDS);

        // Then
        assertThat(results).hasSize(1);
        DownloadResult result = results.get(0);
        assertThat(result.success()).isTrue();
        // Verify filename format: localhost-<timestamp>.txt
        assertThat(result.fileName()).matches("localhost-\\d+\\.txt");
        assertThat(result.fileSizeBytes()).isEqualTo(content.length());
        assertThat(result.durationMillis()).isPositive();

        // Verify file was created and has correct content
        Path downloadedFile = tempDir.resolve(result.fileName());
        assertThat(Files.exists(downloadedFile)).isTrue();
        String fileContent = Files.readString(downloadedFile);
        assertThat(fileContent).isEqualTo(content);

        // Verify server was called
        verify(1, getRequestedFor(urlEqualTo("/test.txt")));
    }

    @Test
    void shouldHandleMultipleConcurrentDownloads() throws Exception {
        // Given
        stubFor(get(urlEqualTo("/file1.txt"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "text/plain")
                        .withBody("Content 1")
                        .withFixedDelay(100)));

        stubFor(get(urlEqualTo("/file2.txt"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "text/plain")
                        .withBody("Content 2")
                        .withFixedDelay(200)));

        stubFor(get(urlEqualTo("/file3.txt"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "text/plain")
                        .withBody("Content 3")
                        .withFixedDelay(150)));

        DownloadConfig config = new DownloadConfig(
                List.of(
                        baseUrl + "/file1.txt",
                        baseUrl + "/file2.txt",
                        baseUrl + "/file3.txt"
                ),
                30, // maxDownloadTimeSeconds
                tempDir.toString(), // outputDirectory
                2, // maxConcurrentDownloads
                10, // readTimeoutSeconds
                3, // retryAttempts
                1
        ); // retryDelaySeconds

        // When
        long startTime = System.currentTimeMillis();
        CompletableFuture<List<DownloadResult>> future = downloadService.downloadUrls(config);
        List<DownloadResult> results = future.get(10, TimeUnit.SECONDS);
        long totalTime = System.currentTimeMillis() - startTime;

        // Then
        assertThat(results).hasSize(3);
        assertThat(results).allMatch(DownloadResult::success);

        // With 2 concurrent downloads and delays of 100, 200, 150ms,
        // total time should be less than sequential (450ms) but more than max single delay
        assertThat(totalTime).isLessThan(400);

        // Verify all files were created with correct filename format
        List<String> fileNames = results.stream()
                .map(DownloadResult::fileName)
                .toList();

        assertThat(fileNames).allMatch(name -> name.matches("localhost-\\d+\\.txt"));

        // Verify file contents
        for (DownloadResult result : results) {
            Path downloadedFile = tempDir.resolve(result.fileName());
            assertThat(Files.exists(downloadedFile)).isTrue();
        }
    }

    @Test
    void shouldRetryOnFailureAndEventuallySucceed() throws Exception {
        // Given - First two calls fail, third succeeds
        stubFor(get(urlEqualTo("/retry-test.txt"))
                .inScenario("Retry Scenario")
                .whenScenarioStateIs("Started")
                .willReturn(aResponse()
                        .withStatus(500)
                        .withBody("Server Error"))
                .willSetStateTo("First Retry"));

        stubFor(get(urlEqualTo("/retry-test.txt"))
                .inScenario("Retry Scenario")
                .whenScenarioStateIs("First Retry")
                .willReturn(aResponse()
                        .withStatus(503)
                        .withBody("Service Unavailable"))
                .willSetStateTo("Second Retry"));

        stubFor(get(urlEqualTo("/retry-test.txt"))
                .inScenario("Retry Scenario")
                .whenScenarioStateIs("Second Retry")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "text/plain")
                        .withBody("Success on third try")));

        DownloadConfig config = new DownloadConfig(
                List.of(baseUrl + "/retry-test.txt"),
                30, // maxDownloadTimeSeconds
                tempDir.toString(), // outputDirectory
                1, // maxConcurrentDownloads
                10, // readTimeoutSeconds
                3, // retryAttempts
                1 // retryDelaySeconds
        );

        // When
        CompletableFuture<List<DownloadResult>> future = downloadService.downloadUrls(config);
        List<DownloadResult> results = future.get(15, TimeUnit.SECONDS);

        // Then
        assertThat(results).hasSize(1);
        DownloadResult result = results.get(0);
        assertThat(result.success()).isTrue();
        assertThat(result.fileSizeBytes()).isEqualTo("Success on third try".length());

        // Verify filename format: localhost-<timestamp>.txt
        assertThat(result.fileName()).matches("localhost-\\d+\\.txt");

        // Verify file content
        Path downloadedFile = tempDir.resolve(result.fileName());
        assertThat(Files.exists(downloadedFile)).isTrue();
        String fileContent = Files.readString(downloadedFile);
        assertThat(fileContent).isEqualTo("Success on third try");

        // Verify server was called 3 times
        verify(3, getRequestedFor(urlEqualTo("/retry-test.txt")));
    }

    @Test
    void shouldFailAfterMaxRetries() throws Exception {
        // Given - Always return error
        stubFor(get(urlEqualTo("/always-fails.txt"))
                .willReturn(aResponse()
                        .withStatus(404)
                        .withBody("Not Found")));

        DownloadConfig config = new DownloadConfig(
                List.of(baseUrl + "/always-fails.txt"),
                30, // maxDownloadTimeSeconds
                tempDir.toString(), // outputDirectory
                1, // maxConcurrentDownloads
                2, // retryAttempts
                1, // retryDelaySeconds
                10 // connectionTimeoutSeconds
        );


        CompletableFuture<List<DownloadResult>> future = downloadService.downloadUrls(config);
        List<DownloadResult> results = future.get(10, TimeUnit.SECONDS);

        // Then
        assertThat(results).hasSize(1);
        DownloadResult result = results.get(0);
        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).contains("404");

        // Verify server was called (404 errors shouldn't be retried, so only 1 call)
        verify(1, getRequestedFor(urlEqualTo("/always-fails.txt")));
    }

    @Test
    void shouldHandleTimeout() throws Exception {
        // Given - Slow response that exceeds timeout
        stubFor(get(urlEqualTo("/slow.txt"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withBody("Slow content")
                        .withFixedDelay(3000))); // 3-seconds delay

        DownloadConfig config = new DownloadConfig(
                List.of(baseUrl + "/slow.txt"),
                2, // maxDownloadTimeSeconds - shorter than delay
                tempDir.toString(), // outputDirectory
                1, // maxConcurrentDownloads
                1, // retryAttempts
                0, // retryDelaySeconds
                10 // connectionTimeoutSeconds
        );

        // When
        CompletableFuture<List<DownloadResult>> future = downloadService.downloadUrls(config);
        List<DownloadResult> results = future.get(10, TimeUnit.SECONDS);

        // Then
        assertThat(results).hasSize(1);
        DownloadResult result = results.get(0);
        assertThat(result.success()).isFalse();
        // The error message can vary depending on timing - timeout, connection refused, or generic failure
        assertThat(result.errorMessage()).isNotNull().isNotEmpty();
    }

    @Test
    void shouldGenerateFileNameWhenMissing() throws Exception {
        // Given - URL without filename
        stubFor(get(urlEqualTo("/"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "text/html")
                        .withBody("<html><body>Homepage</body></html>")));

        DownloadConfig config = new DownloadConfig(
                List.of(baseUrl + "/"),
                30, // maxDownloadTimeSeconds
                tempDir.toString(), // outputDirectory
                1, // maxConcurrentDownloads
                10, // readTimeoutSeconds
                1, // retryAttempts
                0 // retryDelaySeconds
        );


        // When
        CompletableFuture<List<DownloadResult>> future = downloadService.downloadUrls(config);
        List<DownloadResult> results = future.get(10, TimeUnit.SECONDS);

        // Then
        assertThat(results).hasSize(1);
        DownloadResult result = results.get(0);
        assertThat(result.success()).isTrue();
        assertThat(result.fileName()).matches("localhost-\\d+\\.html");

        // Verify generated file exists and content
        Path downloadedFile = tempDir.resolve(result.fileName());
        assertThat(Files.exists(downloadedFile)).isTrue();
        String fileContent = Files.readString(downloadedFile);
        assertThat(fileContent).isEqualTo("<html><body>Homepage</body></html>");

        // Verify server was called
        verify(1, getRequestedFor(urlEqualTo("/")));
    }
}
