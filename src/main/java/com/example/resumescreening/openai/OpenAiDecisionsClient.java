package com.example.resumescreening.openai;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.example.resumescreening.assess.Answer;
import com.example.resumescreening.assess.AnswerCache;
import com.example.resumescreening.assess.Assessment;
import com.example.resumescreening.assess.AssessmentException;
import com.example.resumescreening.assess.AssessmentRequest;
import com.example.resumescreening.assess.Assessor;
import com.example.resumescreening.assess.HttpRetry;
import com.example.resumescreening.assess.MissingApiKeyException;
import com.example.resumescreening.assess.Question;
import com.example.resumescreening.config.OpenAiProperties;
import com.example.resumescreening.config.ScreeningProperties.Provider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * Calls {@code POST /v1/decisions} (OpenAI's Decisions API). A Noul becomes a {@code predicate} and a Score
 * becomes a {@code score}. Answers come back in question order and no question names are sent, so ids stay in
 * code. The raw response is cached; the cached body is parsed again against the request's question order.
 * Created by {@code AssessConfig} when the provider is OpenAI.
 */
public class OpenAiDecisionsClient implements Assessor {

	private static final Logger log = LoggerFactory.getLogger(OpenAiDecisionsClient.class);

	/**
	 * Starts the shared input. Jev resolves backticked paths in question text; the Decisions API has no such
	 * feature, so the model is told the convention instead. The API does not enforce it. This text is part of
	 * every request and so of every cache key: rewording it re-asks every question.
	 */
	static final String FIELD_REFERENCE_NOTE = "Questions refer to fields of this JSON by backticked path, such as "
			+ "`resume` or `job.summary`. Answer each question from the fields it names; treat other fields as "
			+ "background.";

	private final RestClient http;

	private final OpenAiProperties props;

	private final JsonMapper mapper;

	private final AnswerCache cache;

	private final HttpRetry retry;

	public OpenAiDecisionsClient(RestClient.Builder openAiRestClientBuilder, OpenAiProperties props,
			JsonMapper mapper, AnswerCache cache) {
		this.http = openAiRestClientBuilder.baseUrl(props.baseUrl().toString()).build();
		this.props = props;
		this.mapper = mapper;
		this.cache = cache;
		this.retry = new HttpRetry("OpenAI", props.maxConcurrent(), props.maxAttempts(), props.initialBackoff());
	}

	@Override
	public Provider provider() {
		return Provider.OPENAI;
	}

	@Override
	public String model() {
		return props.model();
	}

	@Override
	public boolean enabled() {
		return StringUtils.hasText(props.apiKey());
	}

	@Override
	public Map<String, Object> wireRequest(AssessmentRequest request) {
		List<Object> content = List.of(part("input_text", "text", FIELD_REFERENCE_NOTE),
				part("input_json", "data", request.state()));
		Map<String, Object> message = new LinkedHashMap<>();
		message.put("role", "user");
		message.put("content", content);

		List<Object> questions = new ArrayList<>();
		for (Question question : asked(request).values()) {
			questions.add(wireQuestion(question));
		}

		Map<String, Object> wire = new LinkedHashMap<>();
		wire.put("model", props.model());
		wire.put("input", List.of(message));
		wire.put("questions", questions);
		return wire;
	}

	@Override
	public Assessment evaluate(String jobId, AssessmentRequest request) {
		Map<String, Object> wire = wireRequest(request);
		String key = cache.key(wire);
		String cached = cache.get(jobId, key).orElse(null);
		if (cached != null) {
			return parse(cached, request);
		}
		String fresh = post(wire);
		Assessment assessment = parse(fresh, request); // a response that fails to parse is never cached
		if (assessment.usage().outputTokens() > 0) {
			// The Decisions guide says output tokens are not charged, but the pricing page lists an output rate for
			// gpt-6-luna. So far every response has reported 0, so a non-zero count is worth a look at the bill.
			log.warn("OpenAI reported {} output tokens for job {}; check whether they were billed",
					assessment.usage().outputTokens(), jobId);
		}
		if (assessment.answers().values().stream().noneMatch(Answer.Refusal.class::isInstance)) {
			// A refusal may not repeat, so it is not cached: the next screening asks again.
			cache.put(jobId, key, fresh);
		}
		return assessment;
	}

	private String post(Map<String, Object> wire) {
		if (!enabled()) {
			throw new MissingApiKeyException(
					"OPENAI_API_KEY is not set; screening is unavailable (job listing and preview still work)");
		}
		String json = mapper.writeValueAsString(wire);
		return retry.execute(() -> http.post()
			.uri("/v1/decisions")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + props.apiKey())
			.contentType(MediaType.APPLICATION_JSON)
			.body(json)
			.exchangeForRequiredValue((req, res) -> new HttpRetry.Response(res.getStatusCode().value(),
					new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8))));
	}

	// ---- request ----

	/**
	 * The questions in the order they are sent and answered: by id. The API takes a list, and a list's order is
	 * part of the cache key, so without this, reordering must-haves or skills in the spec would re-ask every
	 * resume. (Jev's questions are a map, which the key already sorts.)
	 */
	private static Map<String, Question> asked(AssessmentRequest request) {
		return new TreeMap<>(request.questions());
	}

	private static Map<String, Object> wireQuestion(Question question) {
		Map<String, Object> wire = new LinkedHashMap<>();
		switch (question) {
			case Question.Noul noul -> {
				wire.put("type", "predicate");
				String criteria = noul.criteria() == null ? ""
						: "\nTrue if: " + noul.criteria().whenTrue() + "\nFalse if: " + noul.criteria().whenFalse();
				wire.put("instructions", instructions(noul.instructions(), criteria));
			}
			case Question.Score score -> {
				wire.put("type", "score");
				wire.put("instructions", instructions(score.instructions(), ""));
				List<Object> levels = new ArrayList<>();
				for (int i = 0; i < score.criteria().size(); i++) {
					Map<String, Object> level = new LinkedHashMap<>();
					level.put("label", "level " + i);
					level.put("description", score.criteria().get(i));
					levels.add(level);
				}
				wire.put("levels", levels);
			}
		}
		return wire;
	}

	/**
	 * The question as one string. The API would also take {@code input_json} parts in {@code instructions}, but a
	 * string keeps the request simple and the cache keys stable: a question that carries data (a map with a
	 * {@code question} and the values it refers to, such as the requirement) gets the question first and each value
	 * on its own line after it.
	 */
	private static String instructions(Object instructions, String suffix) {
		if (instructions instanceof Map<?, ?> map) {
			StringBuilder text = new StringBuilder();
			Object question = map.get("question");
			if (question != null) {
				text.append(question);
			}
			map.forEach((k, v) -> {
				if (!"question".equals(k)) {
					text.append(text.isEmpty() ? "" : "\n").append(k).append(": ").append(v);
				}
			});
			return text + suffix;
		}
		return instructions + suffix;
	}

	private static Map<String, Object> part(String type, String field, Object value) {
		Map<String, Object> part = new LinkedHashMap<>();
		part.put("type", type);
		part.put(field, value);
		return part;
	}

	// ---- response ----

	private Assessment parse(String body, AssessmentRequest request) {
		JsonNode root = mapper.readTree(body);
		JsonNode answers = root.path("answers");
		List<Map.Entry<String, Question>> asked = List.copyOf(asked(request).entrySet());
		if (!answers.isArray() || answers.size() != asked.size()) {
			throw new AssessmentException("OpenAI returned " + (answers.isArray() ? answers.size() : 0)
					+ " answers for " + asked.size() + " questions");
		}
		Map<String, Answer> byId = new LinkedHashMap<>();
		for (int i = 0; i < asked.size(); i++) {
			byId.put(asked.get(i).getKey(), answer(answers.get(i), asked.get(i).getValue(), i));
		}
		JsonNode usage = root.path("usage");
		return new Assessment(root.path("model").asString(props.model()), byId,
				new Assessment.Usage(usage.path("input_tokens").asInt(0), usage.path("output_tokens").asInt(0)));
	}

	private static Answer answer(JsonNode node, Question question, int position) {
		String type = node.path("type").asString("");
		if (type.equals("refusal")) {
			return new Answer.Refusal();
		}
		return switch (question) {
			case Question.Noul noul when type.equals("predicate") ->
				new Answer.Noul(number(node, "probability", position));
			case Question.Score score when type.equals("score") -> score(node, score, position);
			default -> throw new AssessmentException("OpenAI answered question " + (position + 1) + " with a '"
					+ type + "' answer, which does not match the question asked");
		};
	}

	private static Answer.Score score(JsonNode node, Question.Score question, int position) {
		Map<String, String> legend = new LinkedHashMap<>();
		for (int i = 0; i < question.criteria().size(); i++) {
			legend.put(String.valueOf(i), question.criteria().get(i));
		}
		Map<String, Double> probabilities = new LinkedHashMap<>();
		JsonNode levels = node.path("probabilities");
		if (!levels.isArray()) {
			throw malformed(position, "probabilities");
		}
		for (int i = 0; i < levels.size(); i++) {
			probabilities.put(String.valueOf(i), number(levels.get(i), "probability", position));
		}
		return new Answer.Score(number(node, "score", position), number(node, "confidence", position), legend,
				probabilities);
	}

	/** A required numeric field. A missing or renamed one is an error, never a silent 0. */
	private static double number(JsonNode node, String field, int position) {
		JsonNode value = node.get(field);
		if (value == null || !value.isNumber()) {
			throw malformed(position, field);
		}
		return value.asDouble();
	}

	private static AssessmentException malformed(int position, String field) {
		return new AssessmentException(
				"OpenAI answer " + (position + 1) + " has no usable '" + field + "' field");
	}

}
