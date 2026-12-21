package com.logapriya.redirectx;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class RedirectXApplication {

	public static void main(String[] args) {
		SpringApplication.run(RedirectXApplication.class, args);
	}
}
