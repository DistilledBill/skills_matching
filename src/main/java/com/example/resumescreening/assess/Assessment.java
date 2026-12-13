package com.example.resumescreening.assess;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Answers to one request, by question id. TypeSafe's response parses straight into this. */
public record Assessment(String model, Map<String, Answer> answers, Usage usage) {

	public record Usage(@JsonProperty("input_tokens") int inputTokens, @JsonProperty("output_tokens") int outputTokens) {
	}

	/** The answer to a question, whatever its type (including a refusal). */
	public Answer answer(String id) {
		Answer answer = answers.get(id);
		if (answer == null) {
			throw new AssessmentException("The model gave no answer for '" + id + "'");
		}
		return answer;
	}

	public Answer.Noul noul(String id) {
		return answer(id, Answer.Noul.class);
	}

	public Answer.Score score(String id) {
		return answer(id, Answer.Score.class);
	}

	private <T extends Answer> T answer(String id, Class<T> type) {
		Answer answer = answer(id);
		if (!type.isInstance(answer)) {
			throw new AssessmentException("Expected a " + type.getSimpleName().toLowerCase() + " answer for '" + id
					+ "' but got " + answer);
		}
		return type.cast(answer);
	}

}
