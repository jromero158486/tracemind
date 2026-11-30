-- Checkout owns the "checkout" schema; catalog owns "public". Both live in the same local PostgreSQL instance.
CREATE TABLE orders (
    id               uuid        PRIMARY KEY,
    sku              text        NOT NULL CHECK (sku ~ '^[A-Z0-9-]{3,32}$'),
    quantity         integer     NOT NULL CHECK (quantity BETWEEN 1 AND 10),
    unit_price_cents bigint      CHECK (unit_price_cents > 0),
    total_cents      bigint      CHECK (total_cents > 0),
    status           text        NOT NULL CHECK (status IN ('CONFIRMED', 'FAILED')),
    failure_reason   text        CHECK ((status = 'FAILED') = (failure_reason IS NOT NULL)),
    http_status      integer     NOT NULL,
    latency_ms       numeric(10, 3) NOT NULL CHECK (latency_ms >= 0),
    trace_id         text        CHECK (trace_id ~ '^[0-9a-f]{32}$'),
    request_id       text,
    created_at       timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX orders_created_at_idx ON orders (created_at);
CREATE INDEX orders_trace_id_idx ON orders (trace_id);
