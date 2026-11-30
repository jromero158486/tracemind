-- Links each reservation to the distributed trace that made it, so SQL analysis can jump straight to Jaeger and
-- join catalog sales against checkout orders (see sql/analysis/orphan_reservations.sql).
ALTER TABLE sales ADD COLUMN trace_id text CHECK (trace_id ~ '^[0-9a-f]{32}$');

CREATE INDEX sales_trace_id_idx ON sales (trace_id) WHERE trace_id IS NOT NULL;
