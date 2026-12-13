package com.example.resumescreening.config;

import java.nio.file.Path;

import com.example.resumescreening.assess.AnswerCache;
import com.example.resumescreening.assess.Assessor;
import com.example.resumescreening.openai.OpenAiDecisionsClient;
import com.example.resumescreening.typesafe.TypeSafeClient;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Picks the model that answers the questions from {@code screening.provider}. The answer cache follows it, so
 * each provider's answers stay in their own folder and never mix.
 */
@Configuration(proxyBeanMethods = false)
public class AssessConfig {

	@Bean
	AnswerCache answerCache(ScreeningProperties screening, TypeSafeProperties typeSafe, OpenAiProperties openAi,
			JsonMapper mapper) {
		Path dir = switch (screening.provider()) {
			case TYPESAFE -> typeSafe.cacheDir();
			case OPENAI -> openAi.cacheDir();
		};
		return new AnswerCache(dir, mapper);
	}

	@Bean
	Assessor assessor(ScreeningProperties screening, TypeSafeProperties typeSafe, OpenAiProperties openAi,
			RestClient.Builder typeSafeRestClientBuilder, RestClient.Builder openAiRestClientBuilder,
			JsonMapper mapper, AnswerCache cache) {
		return switch (screening.provider()) {
			case TYPESAFE -> new TypeSafeClient(typeSafeRestClientBuilder, typeSafe, mapper, cache);
			case OPENAI -> new OpenAiDecisionsClient(openAiRestClientBuilder, openAi, mapper, cache);
		};
	}

}
