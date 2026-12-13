package com.example.resumescreening.assess;

/** The active provider's API key is not set. The message names the provider's variable. Mapped to 503. */
public class MissingApiKeyException extends RuntimeException {

	public MissingApiKeyException(String message) {
		super(message);
	}

}
