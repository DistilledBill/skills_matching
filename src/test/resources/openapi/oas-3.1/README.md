# Official OpenAPI 3.1 schemas

`ApiSpecTest` validates `docs/api/openapi.yaml` against these files, so the test runs offline. They are unmodified
copies from the OpenAPI Initiative (Apache-2.0), downloaded on 2026-12-16:

| File | Source |
| --- | --- |
| `schema-base-2026-11-05.json` | https://spec.openapis.org/oas/3.1/schema-base/2026-11-05 |
| `schema-2026-11-05.json` | https://spec.openapis.org/oas/3.1/schema/2026-11-05 |
| `dialect-2024-11-10.json` | https://spec.openapis.org/oas/3.1/dialect/2024-11-10 |
| `meta-2024-11-10.json` | https://spec.openapis.org/oas/3.1/meta/2024-11-10 |

`schema-base` is the entry point. It checks the document's structure through `schema`, and checks every Schema
Object against the OpenAPI dialect: JSON Schema 2020-12 (bundled in the `networknt` validator jar) plus
OpenAPI's own keywords from `meta`.

To update: list the current versions at https://spec.openapis.org/oas/, download the newer files, keep their
contents unchanged, and update the file names and IRIs in `ApiSpecTest`. Each file's `$id` must match the IRI the
test maps it to.
