package com.example.url_downloader;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.retry.annotation.EnableRetry;

@SpringBootApplication
@EnableRetry
public class UrlDownloaderApplication {

	public static void main(String[] args) {
		System.setProperty("spring.main.banner-mode", "off");
		System.setProperty("logging.level.root", "INFO");
		SpringApplication.run(UrlDownloaderApplication.class, args);
	}
}
