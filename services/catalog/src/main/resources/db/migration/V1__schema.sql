CREATE TABLE products (
    sku         text    PRIMARY KEY CHECK (sku ~ '^[A-Z0-9-]{3,32}$'),
    name        text    NOT NULL,
    price_cents bigint  NOT NULL CHECK (price_cents > 0),
    stock       integer NOT NULL CHECK (stock >= 0)
);

-- Sales ledger: one row per reservation (plus seeded history). Feeds the "units sold in the last 30 days" figure.
CREATE TABLE sales (
    id       bigserial   PRIMARY KEY,
    sku      text        NOT NULL REFERENCES products (sku),
    quantity integer     NOT NULL CHECK (quantity > 0),
    sold_at  timestamptz NOT NULL DEFAULT now(),
    source   text        NOT NULL DEFAULT 'checkout'
);

CREATE INDEX sales_sku_sold_at_idx ON sales (sku, sold_at);
