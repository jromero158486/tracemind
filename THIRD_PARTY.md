# Third-party components

No third-party source code is copied into this repository. Everything below is pulled in as a dependency or
container image at build/run time and stays under its own licence.

| Component | Version (pinned) | Used for | Licence | Source |
|---|---|---|---|---|
| Spring Boot (webmvc, restclient, validation, actuator, opentelemetry starters) | 4.1.2 | Service runtime, HTTP client instrumentation | Apache-2.0 | https://spring.io/projects/spring-boot |
| Micrometer Observation / Tracing (OTel bridge), Prometheus registry | managed by Boot 4.1.2 (Micrometer 1.17.2, Tracing 1.7.2) | Spans, metrics | Apache-2.0 | https://micrometer.io |
| OpenTelemetry Java SDK + OTLP exporter, `opentelemetry-sdk-testing` | managed by Boot 4.1.2 (1.62.0) | Span export, in-memory exporter in tests | Apache-2.0 | https://github.com/open-telemetry/opentelemetry-java |
| Jackson 3 | managed by Boot 4.1.2 | JSON | Apache-2.0 | https://github.com/FasterXML/jackson |
| JUnit 5, AssertJ, Awaitility | managed by Boot 4.1.2 | Tests | EPL-2.0 / Apache-2.0 / Apache-2.0 | |
| Testcontainers | 2.0.5 (Boot-managed) | Starts collector + Jaeger in integration tests | MIT | https://testcontainers.com |
| Gradle (wrapper) | 9.8.2 | Build | Apache-2.0 | https://gradle.org |
| `otel/opentelemetry-collector-contrib` image | 0.164.0 | Collector (OTLP in, Jaeger + spanmetrics out) | Apache-2.0 | https://github.com/open-telemetry/opentelemetry-collector-contrib |
| `jaegertracing/jaeger` image | 2.22.0 | Trace storage (in-memory) + UI + query API | Apache-2.0 | https://github.com/jaegertracing/jaeger |
| `prom/prometheus` image | v3.15.1 | Metrics scraping | Apache-2.0 | https://github.com/prometheus/prometheus |
| `eclipse-temurin` images | 21-jdk-noble / 21-jre-noble | Build / runtime base image | GPLv2 + Classpath Exception (OpenJDK) | https://adoptium.net |
| gitleaks | v8.30.1 | Secret scanning (CI, optional pre-commit) | MIT | https://github.com/gitleaks/gitleaks |

## Reference only (no code reused)

- **OpenTelemetry Demo** (https://opentelemetry.io/docs/demo/, Apache-2.0) is used as an architectural reference
  for what a realistic multi-service setup looks like. No code, configs or assets were copied from it; the
  collector config in `deploy/otel-collector/config.yaml` was written from the collector documentation.

## Build infrastructure

`settings.gradle` resolves Maven artifacts from Google's public Maven Central mirror
(`maven-central.storage-download.googleapis.com`) before Maven Central itself, because Central rate-limits
(HTTP 429) some shared CI/VM IP ranges. The artefacts are byte-identical Central artefacts; override with
`-Ptracemind.mavenMirror=<url>` if needed.
