package com.example.moogle;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(SearchSettings.class)
public class MoogleApplication {

	public static void main(String[] args) {
		SpringApplication.run(MoogleApplication.class, args);
	}

}
