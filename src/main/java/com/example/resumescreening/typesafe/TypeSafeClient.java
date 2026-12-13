package com.example.resumescreening.typesafe;

import java.nio.charset.StandardCharsets;

import com.example.resumescreening.assess.AnswerCache;
import com.example.resumescreening.assess.Assessment;
import com.example.resumescreening.assess.AssessmentRequest;
import com.example.resumescreening.assess.Assessor;
import com.example.resumescreening.assess.HttpRetry;
import com.example.resumescreening.assess.MissingApiKeyException;
import com.example.resumescreening.config.ScreeningProperties.Provider;
import com.example.resumescreening.config.TypeSafeProperties;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * Calls {@code POST /v1/systemone} over HTTP (TypeSafe has no Java SDK). Responses are cached; transient
 * failures are retried by {@link HttpRetry}. Created by {@code AssessConfig} when the provider is TypeSafe.
 */
public class TypeSafeClient implements Assessor {

	private final RestClient http;

	private final TypeSafeProperties props;

	private final JsonMapper mapper;

	private final AnswerCache cache;

	private final HttpRetry retry;

	public TypeSafeClient(RestClient.Builder typeSafeRestClientBuilder, TypeSafeProperties props, JsonMapper mapper,
			AnswerCache cache) {
		this.http = typeSafeRestClientBuilder.baseUrl(props.baseUrl().toString()).build();
		this.props = props;
		this.mapper = mapper;
		this.cache = cache;
		this.retry = new HttpRetry("TypeSafe", props.maxConcurrent(), props.maxAttempts(), props.initialBackoff());
	}

	@Override
	public Provider provider() {
		return Provider.TYPESAFE;
	}

	@Override
	public String model() {
		return props.model();
	}

	@Override
	public boolean enabled() {
		return StringUtils.hasText(props.apiKey());
	}

	/** Its JSON is the System One body, and its hash is the cache key, so this must stay exactly as it was. */
	@Override
	public SystemOneRequest wireRequest(AssessmentRequest request) {
		return new SystemOneRequest(request.state(), props.model(), request.questions());
	}

	@Override
	public Assessment evaluate(String jobId, AssessmentRequest request) {
		SystemOneRequest wire = wireRequest(request);
		String key = cache.key(wire);
		String body = cache.get(jobId, key).orElseGet(() -> {
			String fresh = post(wire);
			cache.put(jobId, key, fresh);
			return fresh;
		});
		return mapper.readValue(body, Assessment.class);
	}

	private String post(SystemOneRequest request) {
		if (!enabled()) {
			throw new MissingApiKeyException(
					"TYPESAFE_API_KEY is not set; screening is unavailable (job listing and preview still work)");
		}
		String json = mapper.writeValueAsString(request);
		return retry.execute(() -> http.post()
			.uri("/v1/systemone")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + props.apiKey())
			.contentType(MediaType.APPLICATION_JSON)
			.body(json)
			.exchangeForRequiredValue((req, res) -> new HttpRetry.Response(res.getStatusCode().value(),
					new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8))));
	}

}
