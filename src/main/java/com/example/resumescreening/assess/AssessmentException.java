package com.example.resumescreening.assess;

/** The assessment API failed, returned an error status, or returned an unexpected answer. Mapped to 502. */
public class AssessmentException extends RuntimeException {

	private final Integer status;

	public AssessmentException(String message) {
		this(message, null, null);
	}

	public AssessmentException(String message, Integer status, Throwable cause) {
		super(message, cause);
		this.status = status;
	}

	/** Upstream HTTP status, or null when no response was received. */
	public Integer status() {
		return status;
	}

}
