package com.example.resumescreening.config;

import java.nio.file.Path;
import java.util.Locale;

import com.fasterxml.jackson.annotation.JsonValue;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param jobsDir    folder of job spec YAML files, loaded at startup
 * @param resumesDir root that folder-based screening is confined to
 * @param provider   the model that answers the questions; one is active per run. An unknown value stops the app
 *                   from starting.
 */
@ConfigurationProperties("screening")
public record ScreeningProperties(Path jobsDir, Path resumesDir, Provider provider) {

	/** A blank {@code SCREENING_PROVIDER} (set but empty) binds to null; treat it as unset. */
	public ScreeningProperties {
		if (provider == null) {
			provider = Provider.TYPESAFE;
		}
	}

	/** Which assessment API answers the questions. */
	public enum Provider {

		TYPESAFE, OPENAI;

		/** {@code "typesafe"} or {@code "openai"}, as the web app and the config file spell it. */
		@JsonValue
		public String json() {
			return name().toLowerCase(Locale.ROOT);
		}

	}

}
