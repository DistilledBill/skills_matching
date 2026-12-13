package com.example.resumescreening.config;

import com.example.resumescreening.assess.Assessor;
import com.example.resumescreening.typesafe.TypeSafeClient;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/** A blank {@code screening.provider} (as from {@code SCREENING_PROVIDER=} in .env) falls back to TypeSafe. */
@SpringBootTest(properties = "screening.provider=")
class AssessConfigDefaultTest {

	@Autowired
	Assessor assessor;

	@Test
	void blankProviderFallsBackToTypeSafe() {
		assertThat(assessor).isInstanceOf(TypeSafeClient.class);
	}

}
