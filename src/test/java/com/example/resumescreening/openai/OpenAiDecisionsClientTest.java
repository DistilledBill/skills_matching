package com.example.resumescreening.openai;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.example.resumescreening.assess.Answer;
import com.example.resumescreening.assess.AnswerCache;
import com.example.resumescreening.assess.Assessment;
import com.example.resumescreening.assess.AssessmentException;
import com.example.resumescreening.assess.AssessmentRequest;
import com.example.resumescreening.assess.MissingApiKeyException;
import com.example.resumescreening.assess.Question;
import com.example.resumescreening.config.OpenAiProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpenAiDecisionsClientTest {

	private static final String URL = "https://api.openai.test/v1/decisions";

	private static final String JOB = "test_job";

	private static final String RESPONSE = """
			{
			  "model": "gpt-6-luna",
			  "answers": [
			    {"type": "predicate", "name": null, "probability": 0.93},
			    {"type": "score", "name": null, "score": 2.52, "confidence": 0.7,
			     "probabilities": [
			       {"value": 0, "label": "level 0", "probability": 0.0},
			       {"value": 1, "label": "level 1", "probability": 0.0},
			       {"value": 2, "label": "level 2", "probability": 0.48},
			       {"value": 3, "label": "level 3", "probability": 0.52}]}
			  ],
			  "usage": {"input_tokens": 535, "input_tokens_details": {"cached_tokens": 0}, "output_tokens": 0,
			            "total_tokens": 535}
			}
			""";

	@TempDir
	Path cacheDir;

	private final JsonMapper mapper = JsonMapper.builder().build();

	private MockRestServiceServer server;

	private OpenAiDecisionsClient client;

	@BeforeEach
	void setUp() {
		client = client("test-key");
	}

	private OpenAiDecisionsClient client(String apiKey) {
		OpenAiProperties props = new OpenAiProperties(apiKey, URI.create("https://api.openai.test"), "gpt-6-luna", 2,
				3, Duration.ofMillis(1), Duration.ofSeconds(5), cacheDir);
		RestClient.Builder builder = RestClient.builder();
		server = MockRestServiceServer.bindTo(builder).build();
		return new OpenAiDecisionsClient(builder, props, mapper, new AnswerCache(cacheDir, mapper));
	}

	private static AssessmentRequest request(String resume) {
		Map<String, Question> questions = new LinkedHashMap<>();
		questions.put("must_python", new Question.Noul(
				new LinkedHashMap<>(Map.of("requirement", "Has used Python professionally", "question",
						"Does `resume` show evidence that the candidate meets `requirement`?")),
				new Question.NoulCriteria("yes means", "no means")));
		questions.put("skill_depth", new Question.Score("How deep?", List.of("none", "some", "regular", "deep")));
		return new AssessmentRequest(Map.of("resume", resume), questions);
	}

	@Test
	void sendsFieldNoteThenStateThenQuestionsWithoutNames() {
		server.expect(requestTo(URL))
			.andExpect(method(HttpMethod.POST))
			.andExpect(header("Authorization", "Bearer test-key"))
			.andExpect(content().json("""
					{
					  "model": "gpt-6-luna",
					  "input": [{
					    "role": "user",
					    "content": [
					      {"type": "input_text", "text": "%s"},
					      {"type": "input_json", "data": {"resume": "Python dev"}}
					    ]
					  }],
					  "questions": [
					    {
					      "type": "predicate",
					      "instructions": "Does `resume` show evidence that the candidate meets `requirement`?\\nrequirement: Has used Python professionally\\nTrue if: yes means\\nFalse if: no means"
					    },
					    {
					      "type": "score",
					      "instructions": "How deep?",
					      "levels": [
					        {"label": "level 0", "description": "none"},
					        {"label": "level 1", "description": "some"},
					        {"label": "level 2", "description": "regular"},
					        {"label": "level 3", "description": "deep"}
					      ]
					    }
					  ]
					}
					""".formatted(OpenAiDecisionsClient.FIELD_REFERENCE_NOTE), JsonCompareMode.STRICT))
			.andRespond(withSuccess(RESPONSE, MediaType.APPLICATION_JSON));

		client.evaluate(JOB, request("Python dev"));

		server.verify();
	}

	@Test
	void mapsAnswersToQuestionIdsByOrder() {
		server.expect(requestTo(URL)).andRespond(withSuccess(RESPONSE, MediaType.APPLICATION_JSON));

		Assessment assessment = client.evaluate(JOB, request("Python dev"));

		assertThat(assessment.noul("must_python").noul()).isEqualTo(0.93);
		Answer.Score score = assessment.score("skill_depth");
		assertThat(score.score()).isEqualTo(2.52);
		assertThat(score.confidence()).isEqualTo(0.7);
		assertThat(score.probabilities()).containsEntry("3", 0.52);
		assertThat(score.legend()).containsEntry("2", "regular");
		assertThat(assessment.usage().inputTokens()).isEqualTo(535);
	}

	@Test
	@ExtendWith(OutputCaptureExtension.class)
	void outputTokensAreFlaggedBecauseTheirPriceIsUnclear(CapturedOutput output) {
		server.expect(requestTo(URL))
			.andRespond(withSuccess(RESPONSE.replace("\"output_tokens\": 0", "\"output_tokens\": 12"),
					MediaType.APPLICATION_JSON));

		client.evaluate(JOB, request("Python dev"));

		assertThat(output).contains("OpenAI reported 12 output tokens for job test_job");
	}

	@Test
	@ExtendWith(OutputCaptureExtension.class)
	void noOutputTokensNoWarning(CapturedOutput output) {
		server.expect(requestTo(URL)).andRespond(withSuccess(RESPONSE, MediaType.APPLICATION_JSON));

		client.evaluate(JOB, request("Python dev"));

		assertThat(output).doesNotContain("output tokens");
	}

	@Test
	void answerCountMismatchIs502Material() {
		server.expect(requestTo(URL))
			.andRespond(withSuccess("""
					{"model": "gpt-6-luna", "answers": [{"type": "predicate", "probability": 0.5}]}
					""", MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> client.evaluate(JOB, request("x"))).isInstanceOf(AssessmentException.class)
			.hasMessageContaining("1 answers for 2 questions");
	}

	@Test
	void answerOfTheWrongTypeIsAnError() {
		server.expect(requestTo(URL))
			.andRespond(withSuccess("""
					{"model": "m", "answers": [
					  {"type": "score", "score": 1, "confidence": 1, "probabilities": []},
					  {"type": "score", "score": 1, "confidence": 1, "probabilities": []}]}
					""", MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> client.evaluate(JOB, request("x"))).isInstanceOf(AssessmentException.class)
			.hasMessageContaining("does not match");
	}

	@Test
	void parsesRefusals() {
		server.expect(requestTo(URL))
			.andRespond(withSuccess("""
					{"model": "gpt-6-luna", "answers": [
					  {"type": "refusal", "name": null},
					  {"type": "score", "score": 1, "confidence": 0.5,
					   "probabilities": [{"value": 1, "label": "level 1", "probability": 1.0}]}]}
					""", MediaType.APPLICATION_JSON));

		Assessment assessment = client.evaluate(JOB, request("x"));

		assertThat(assessment.answer("must_python")).isInstanceOf(Answer.Refusal.class);
		assertThat(assessment.score("skill_depth").score()).isEqualTo(1.0);
	}

	@Test
	void retriesRateLimitAndServerErrors() {
		server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
		server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
		server.expect(requestTo(URL)).andRespond(withSuccess(RESPONSE, MediaType.APPLICATION_JSON));

		Assessment assessment = client.evaluate(JOB, request("retry me"));

		server.verify();
		assertThat(assessment.noul("must_python").noul()).isEqualTo(0.93);
	}

	@Test
	void doesNotRetryClientErrors() {
		server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.BAD_REQUEST).body("{\"error\":\"bad\"}"));

		assertThatThrownBy(() -> client.evaluate(JOB, request("bad"))).isInstanceOfSatisfying(
				AssessmentException.class, ex -> assertThat(ex.status()).isEqualTo(400));
		server.verify();
	}

	@Test
	void missingKeyIsReportedWithTheOpenAiVariable() {
		assertThatThrownBy(() -> client(" ").evaluate(JOB, request("x"))).isInstanceOf(MissingApiKeyException.class)
			.hasMessageContaining("OPENAI_API_KEY");
	}

	@Test
	void cachedAnswerNeedsNoKeyAndNoCall() {
		server.expect(requestTo(URL)).andRespond(withSuccess(RESPONSE, MediaType.APPLICATION_JSON));
		Assessment first = client.evaluate(JOB, request("cached"));

		Assessment second = client(" ").evaluate(JOB, request("cached"));

		assertThat(second).isEqualTo(first);
	}

	@Test
	void aMissingOrRenamedFieldIsAnErrorNotZero() {
		server.expect(requestTo(URL))
			.andRespond(withSuccess("""
					{"model": "m", "answers": [
					  {"type": "predicate", "value": 0.9},
					  {"type": "score", "score": 1, "confidence": 1, "probabilities": []}]}
					""", MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> client.evaluate(JOB, request("x"))).isInstanceOf(AssessmentException.class)
			.hasMessageContaining("'probability'");
	}

	@Test
	void aScoreWithoutConfidenceIsAnError() {
		server.expect(requestTo(URL))
			.andRespond(withSuccess("""
					{"model": "m", "answers": [
					  {"type": "predicate", "probability": 0.9},
					  {"type": "score", "score": 1, "probabilities": []}]}
					""", MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> client.evaluate(JOB, request("x"))).isInstanceOf(AssessmentException.class)
			.hasMessageContaining("'confidence'");
	}

	@Test
	void aResponseThatFailsToParseIsNotCached() {
		server.expect(requestTo(URL))
			.andRespond(withSuccess("""
					{"model": "m", "answers": [{"type": "predicate", "probability": 0.5}]}
					""", MediaType.APPLICATION_JSON));
		// The same request goes to the API again, and the good answer is then served and cached.
		server.expect(requestTo(URL)).andRespond(withSuccess(RESPONSE, MediaType.APPLICATION_JSON));
		assertThatThrownBy(() -> client.evaluate(JOB, request("retry"))).isInstanceOf(AssessmentException.class);

		assertThat(client.evaluate(JOB, request("retry")).noul("must_python").noul()).isEqualTo(0.93);
		assertThat(client(" ").evaluate(JOB, request("retry")).noul("must_python").noul()).isEqualTo(0.93);
	}

	@Test
	void aResponseWithARefusalIsNotCached() {
		server.expect(requestTo(URL))
			.andRespond(withSuccess("""
					{"model": "m", "answers": [
					  {"type": "refusal"},
					  {"type": "score", "score": 1, "confidence": 0.5, "probabilities": []}]}
					""", MediaType.APPLICATION_JSON));
		server.expect(requestTo(URL)).andRespond(withSuccess(RESPONSE, MediaType.APPLICATION_JSON));
		assertThat(client.evaluate(JOB, request("again")).answer("must_python")).isInstanceOf(Answer.Refusal.class);

		assertThat(client.evaluate(JOB, request("again")).answer("must_python")).isInstanceOf(Answer.Noul.class);
		server.verify();
	}

	@Test
	void questionOrderDoesNotChangeTheRequestOrItsCacheKey() {
		AssessmentRequest forward = request("same");
		Map<String, Question> reversed = new LinkedHashMap<>();
		List.copyOf(forward.questions().keySet()).reversed().forEach(id -> reversed.put(id, forward.questions().get(id)));
		AssessmentRequest backward = new AssessmentRequest(forward.state(), reversed);
		AnswerCache cache = new AnswerCache(cacheDir, mapper);

		assertThat(cache.key(client.wireRequest(backward))).isEqualTo(cache.key(client.wireRequest(forward)));
	}

}
