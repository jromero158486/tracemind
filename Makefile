.PHONY: up smoke down test it check logs

up:      ## build images and start the lab; returns once all services are healthy
	docker compose up --build --wait

smoke:   ## send a checkout request and verify the cross-service trace in Jaeger
	python3 scripts/smoke_trace.py

down:
	docker compose down --remove-orphans

logs:
	docker compose logs -f gateway checkout catalog

test:    ## unit + HTTP tests; PostgreSQL tests need Docker
	./gradlew test

it:      ## Testcontainers end-to-end trace tests (needs Docker)
	./gradlew :integration-tests:integrationTest

check: test it
