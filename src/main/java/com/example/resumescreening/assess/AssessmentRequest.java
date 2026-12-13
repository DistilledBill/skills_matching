package com.example.resumescreening.assess;

import java.util.Map;

/**
 * What to ask about one resume, independent of the model: the state it is assessed from and the typed questions.
 * Question ids are for code only; they are never sent to a model.
 */
public record AssessmentRequest(Object state, Map<String, Question> questions) {
}
