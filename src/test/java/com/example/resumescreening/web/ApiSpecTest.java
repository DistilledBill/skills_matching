package com.example.resumescreening.web;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.example.resumescreening.assess.Assessor;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps {@code docs/api/openapi.yaml} honest. The spec is written by hand, so these tests fail when a controller
 * gains, loses or renames an endpoint without the spec following, or when the file stops being valid OpenAPI.
 * They do not check parameters or response shapes against the code; that part is still a review job.
 */
@SpringBootTest
class ApiSpecTest {

	private static final Path SPEC = Path.of("docs/api/openapi.yaml");

	private static final Set<String> HTTP_METHODS = Set.of("get", "put", "post", "delete", "patch", "head", "options");

	@MockitoBean
	Assessor assessor;

	@Autowired
	RequestMappingHandlerMapping handlerMapping;

	private static final String OAS = "https://spec.openapis.org/oas/3.1/";

	private static final String OAS_SCHEMA_BASE = OAS + "schema-base/2026-11-05";

	/** Each official schema's IRI (its {@code $id}) and its vendored copy. */
	private static final Map<String, String> OFFICIAL_SCHEMAS = Map.of(
			OAS_SCHEMA_BASE, resource("schema-base-2026-11-05.json"),
			OAS + "schema/2026-11-05", resource("schema-2026-11-05.json"),
			OAS + "dialect/2024-11-10", resource("dialect-2024-11-10.json"),
			OAS + "meta/2024-11-10", resource("meta-2024-11-10.json"));

	private final JsonNode spec = YAMLMapper.builder().build().readTree(readSpec());

	@Test
	void documentsExactlyTheEndpointsTheControllersServe() {
		Set<String> served = new TreeSet<>();
		handlerMapping.getHandlerMethods().keySet().forEach(info -> {
			if (info.getPathPatternsCondition() == null) {
				return;
			}
			for (String pattern : info.getPathPatternsCondition().getPatternValues()) {
				if (pattern.startsWith("/api")) {
					info.getMethodsCondition().getMethods().forEach(m -> served.add(m.name() + " " + pattern));
				}
			}
		});
		Set<String> documented = new TreeSet<>();
		spec.get("paths").properties().forEach(path -> path.getValue().propertyNames().stream()
			.filter(HTTP_METHODS::contains)
			.forEach(method -> documented.add(method.toUpperCase() + " " + path.getKey())));

		assertThat(served).as("served by a controller but missing from docs/api/openapi.yaml")
			.isNotEmpty()
			.isSubsetOf(documented);
		assertThat(documented).as("documented in docs/api/openapi.yaml but not served").isSubsetOf(served);
	}

	@Test
	void refsResolveAndPathParametersMatchTheirTemplates() {
		List<String> problems = new ArrayList<>();
		checkRefs(spec, "", problems);
		Set<String> operationIds = new HashSet<>();
		spec.get("paths").properties().forEach(path -> {
			Set<String> template = new TreeSet<>();
			Matcher names = Pattern.compile("\\{(\\w+)}").matcher(path.getKey());
			while (names.find()) {
				template.add(names.group(1));
			}
			path.getValue().properties().stream().filter(op -> HTTP_METHODS.contains(op.getKey())).forEach(op -> {
				String where = op.getKey().toUpperCase() + " " + path.getKey();
				Set<String> declared = new TreeSet<>();
				for (JsonNode parameter : op.getValue().path("parameters")) {
					JsonNode resolved = parameter.has("$ref") ? resolve(parameter.get("$ref").asString()) : parameter;
					if (resolved != null && "path".equals(resolved.path("in").asString())) {
						declared.add(resolved.path("name").asString());
					}
				}
				if (!declared.equals(template)) {
					problems.add(where + ": path parameters " + declared + " do not match " + template);
				}
				String id = op.getValue().path("operationId").asString("");
				if (id.isEmpty() || !operationIds.add(id)) {
					problems.add(where + ": operationId '" + id + "' is missing or not unique");
				}
				if (!op.getValue().path("responses").isObject() || op.getValue().get("responses").isEmpty()) {
					problems.add(where + ": no responses");
				}
			});
		});
		assertThat(problems).isEmpty();
	}

	/**
	 * The strict check: the official OpenAPI 3.1 schema, including every Schema Object against JSON Schema 2020-12
	 * plus OpenAPI's keywords, so a typo such as {@code type: integr} fails. The schemas are vendored in
	 * {@code src/test/resources/openapi/oas-3.1/} and nothing is fetched over the network.
	 */
	@Test
	void matchesTheOfficialOpenApiSchema() {
		SchemaRegistry registry = SchemaRegistry.withDialect(Dialects.getDraft202012(),
				builder -> builder.schemas(OFFICIAL_SCHEMAS::get)
					.schemaLoader(loader -> loader.fetchRemoteResources(false)));
		Schema schema = registry.getSchema(SchemaLocation.of(OAS_SCHEMA_BASE));

		List<String> errors = schema.validate(spec).stream().map(Error::toString).toList();

		assertThat(errors).as("docs/api/openapi.yaml against " + OAS_SCHEMA_BASE).isEmpty();
	}

	private void checkRefs(JsonNode node, String path, List<String> problems) {
		if (node.isObject()) {
			node.properties().forEach(entry -> {
				if (entry.getKey().equals("$ref") && entry.getValue().isString()) {
					if (resolve(entry.getValue().asString()) == null) {
						problems.add("unresolved $ref " + entry.getValue().asString() + " at " + path);
					}
				}
				else {
					checkRefs(entry.getValue(), path + "/" + entry.getKey(), problems);
				}
			});
		}
		else if (node.isArray()) {
			for (int i = 0; i < node.size(); i++) {
				checkRefs(node.get(i), path + "[" + i + "]", problems);
			}
		}
	}

	/** The node a local {@code #/a/b} reference points to, or null. */
	private JsonNode resolve(String ref) {
		if (!ref.startsWith("#/")) {
			return null;
		}
		JsonNode node = spec;
		for (String part : ref.substring(2).split("/")) {
			node = node.get(part);
			if (node == null) {
				return null;
			}
		}
		return node;
	}

	private static String resource(String name) {
		try (InputStream in = ApiSpecTest.class.getResourceAsStream("/openapi/oas-3.1/" + name)) {
			if (in == null) {
				throw new IllegalStateException("Missing test resource openapi/oas-3.1/" + name);
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (java.io.IOException ex) {
			throw new java.io.UncheckedIOException(ex);
		}
	}

	private static String readSpec() {
		try {
			return Files.readString(SPEC);
		}
		catch (java.io.IOException ex) {
			throw new java.io.UncheckedIOException(ex);
		}
	}

}
