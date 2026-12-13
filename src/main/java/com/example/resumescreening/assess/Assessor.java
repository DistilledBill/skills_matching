package com.example.resumescreening.assess;

import com.example.resumescreening.config.ScreeningProperties.Provider;

/** The model that answers the questions. One is active per run, picked by {@code screening.provider}. */
public interface Assessor {

	Provider provider();

	String model();

	/** Whether the provider's API key is set, so screening can run. Preview works either way. */
	boolean enabled();

	/** The exact body sent to the provider, without sending it. Its hash is the cache key. */
	Object wireRequest(AssessmentRequest request);

	/**
	 * Answers the request, from the provider's cache if the same request was asked before.
	 *
	 * @param jobId the job this request screens for; its answers are cached in that job's folder
	 */
	Assessment evaluate(String jobId, AssessmentRequest request);

}
