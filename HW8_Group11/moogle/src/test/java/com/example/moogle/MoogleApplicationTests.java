package com.example.moogle;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class MoogleApplicationTests {

	@Autowired
	private SearchSettings searchSettings;

	@Test
	void contextLoadsAndBindsSearchSettings() {
		assertThat(searchSettings).isEqualTo(new SearchSettings(30000,
				new SearchSettings.Crawl(3, 8, 32), new SearchSettings.Cache(100, 600)));
	}

}
