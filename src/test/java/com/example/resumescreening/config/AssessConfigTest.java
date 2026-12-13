package com.example.resumescreening.config;

import com.example.resumescreening.assess.Assessor;
import com.example.resumescreening.openai.OpenAiDecisionsClient;
import org.junit.jupiter.api.Test;

import com.example.resumescreening.ResumeScreeningApplication;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** With {@code screening.provider=openai}; nothing here calls a real API. */
@SpringBootTest(properties = "screening.provider=openai")
@AutoConfigureMockMvc
class AssessConfigTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	Assessor assessor;

	@Test
	void bootsWithOpenAiAndPreviewsItsWireFormat() throws Exception {
		assertThat(assessor).isInstanceOf(OpenAiDecisionsClient.class);

		mvc.perform(post("/api/screenings/senior_backend_engineer/preview").param("path",
				"senior_backend_engineer_candidates"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.provider").value("openai"))
			.andExpect(jsonPath("$.model").value("gpt-6-luna"))
			.andExpect(jsonPath("$.wire.model").value("gpt-6-luna"))
			.andExpect(jsonPath("$.wire.input[0].content[0].type").value("input_text"))
			.andExpect(jsonPath("$.wire.input[0].content[0].text").value(startsWith("Questions refer to fields")))
			.andExpect(jsonPath("$.wire.input[0].content[1].type").value("input_json"))
			.andExpect(jsonPath("$.wire.questions[*].type").value(hasItems("predicate", "score")))
			.andExpect(jsonPath("$.wire.questions[0].name").doesNotExist());
	}

	@Test
	void modelEndpointReportsOpenAi() throws Exception {
		mvc.perform(get("/api/screenings/model"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.provider").value("openai"))
			.andExpect(jsonPath("$.model").value("gpt-6-luna"));
	}

	@Test
	void screeningWithoutAKeyIs503NamingOpenAi() throws Exception {
		mvc.perform(post("/api/screenings/senior_backend_engineer/folder").param("path",
				"senior_backend_engineer_candidates"))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.detail").value(containsString("OPENAI_API_KEY")));
	}

	@Test
	void unknownProviderStopsStartup() {
		SpringApplication app = new SpringApplication(ResumeScreeningApplication.class);
		app.setWebApplicationType(WebApplicationType.NONE);

		assertThatThrownBy(() -> app.run("--screening.provider=gemini").close()).isInstanceOf(Exception.class);
	}

}
