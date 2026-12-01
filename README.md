# TraceMind

A local observability lab for a checkout system. Follow requests across gateway, checkout and catalog services, inspect their traces, and compare latency and errors before, during and after an injected fault.

Try the [interactive demo](https://jromero158486.github.io/tracemind/) in your browser. It uses example data for all five scenarios and needs no backend. The live services, database and console run locally with Docker Compose.

![TraceMind incident analysis and service map](assets/preview.png)

*Interactive demo with example data.*

## What it does

Explore the service map, filter traces by service or errors, and open a trace to inspect its spans and timing. Charts show request rate, error ratio and latency percentiles.

Five scenarios reproduce a slow SQL query, N+1 queries, a timeout, a pricing exception and connection-pool exhaustion. The incident view compares the affected period with the baseline and recovery period, showing where time was spent and where errors appeared.

The console uses sampled traces and histogram estimates. Its findings help investigate the injected faults; they are not automatic root-cause detection.

## Tech stack

- Java 21, Spring Boot and Gradle for the services.
- React, TypeScript, Vite and D3 for the console.
- Micrometer and OpenTelemetry for instrumentation.
- OpenTelemetry Collector, Jaeger and Prometheus for traces and metrics.
- PostgreSQL and Flyway for products, sales and orders.
- JUnit, Testcontainers, Vitest and Playwright for tests.

## Data

Products and sales history are generated locally. Requests create checkout orders, reservations, traces and metrics. No external dataset or API key is needed for the base stack.

Jaeger stores traces in memory, so they disappear when it restarts. Measurements reflect the local machine and demo workload.

## Run locally

Install Docker with Compose v2 and run from the repository root:

```sh
docker compose up --build --wait
```

Open the [console](http://localhost:3000), [Jaeger](http://localhost:16686) or [Prometheus](http://localhost:9090).

To generate traffic and try a fault scenario, use Python 3 from the same directory:

```sh
python scripts/generate_traffic.py --duration 60 --rate 4
python scripts/run_scenario.py slow-query
```

The scenario script measures baseline, fault and recovery phases. The other scenario names are `n-plus-one`, `timeout`, `exception` and `pool-exhaustion`.

Stop the stack with:

```sh
docker compose down
```

## Licence

Code: all rights reserved; see [LICENSE.md](LICENSE.md). Dependencies retain their own licences, listed in [THIRD_PARTY.md](THIRD_PARTY.md).
