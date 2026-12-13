package com.example.resumescreening.assess;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.web.client.ResourceAccessException;

/**
 * Sends one HTTP request with the policy every assessor shares: a semaphore caps in-flight requests, and
 * 429/500/502/503/504/529 and connection errors are retried with exponential backoff and jitter.
 */
public final class HttpRetry {

	private static final Logger log = LoggerFactory.getLogger(HttpRetry.class);

	private static final Set<Integer> RETRYABLE = Set.of(429, 500, 502, 503, 504, 529);

	public record Response(int status, String body) {
	}

	private final String service;

	private final int maxAttempts;

	private final Duration initialBackoff;

	private final Semaphore inFlight;

	/** @param service name used in log and error messages, such as "TypeSafe" */
	public HttpRetry(String service, int maxConcurrent, int maxAttempts, Duration initialBackoff) {
		this.service = service;
		this.maxAttempts = maxAttempts;
		this.initialBackoff = initialBackoff;
		this.inFlight = new Semaphore(maxConcurrent);
	}

	/** Runs {@code send} until it succeeds, fails for good, or runs out of attempts. Returns the 2xx body. */
	public String execute(Supplier<Response> send) {
		Duration backoff = initialBackoff;
		for (int attempt = 1;; attempt++) {
			boolean lastAttempt = attempt >= maxAttempts;
			Response response;
			inFlight.acquireUninterruptibly();
			try {
				response = send.get();
			}
			catch (ResourceAccessException ex) {
				if (lastAttempt) {
					throw new AssessmentException(service + " request failed: " + ex.getMessage(), null, ex);
				}
				log.warn("{} request failed (attempt {}): {}", service, attempt, ex.getMessage());
				response = null;
			}
			finally {
				inFlight.release();
			}
			if (response != null) {
				if (response.status() >= 200 && response.status() < 300) {
					return response.body();
				}
				if (!RETRYABLE.contains(response.status()) || lastAttempt) {
					throw new AssessmentException(service + " returned " + response.status() + ": " + response.body(),
							response.status(), null);
				}
				log.warn("{} returned {} (attempt {}), retrying", service, response.status(), attempt);
			}
			sleep(backoff);
			backoff = backoff.multipliedBy(2);
		}
	}

	private void sleep(Duration backoff) {
		long jitter = ThreadLocalRandom.current().nextLong(backoff.toMillis() / 4 + 1);
		try {
			Thread.sleep(backoff.toMillis() + jitter);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new AssessmentException("Interrupted while retrying " + service + " request", null, ex);
		}
	}

}
