-- Generated, clearly fictional demo data. Deterministic apart from being relative to the time of migration.
INSERT INTO products (sku, name, price_cents, stock) VALUES
    ('LAMP-001',  'Desk lamp (demo)',          2999,  ${initial_stock}),
    ('MUG-002',   'Ceramic mug (demo)',        1250,  ${initial_stock}),
    ('BOOK-003',  'Paperback notebook (demo)', 899,   ${initial_stock}),
    ('CABLE-004', 'USB-C cable (demo)',        1599,  ${initial_stock}),
    ('CHAIR-005', 'Office chair (demo)',       18900, ${initial_stock});

INSERT INTO products (sku, name, price_cents, stock)
SELECT format('ITEM-%s', lpad(g::text, 4, '0')), format('Generated item %s (demo)', g), 500 + (g * 137) % 9500,
       ${initial_stock}
FROM generate_series(6, 200) AS g;

-- ~90 days of sales history spread round-robin over all products.
INSERT INTO sales (sku, quantity, sold_at, source)
SELECT skus.arr[1 + g % array_length(skus.arr, 1)], 1 + g % 3, now() - ((g::bigint * 7919) % 129600) * interval '1 minute',
       'seed'
FROM generate_series(1, ${sales_history_rows}) AS g,
     (SELECT array_agg(sku ORDER BY sku) AS arr FROM products) AS skus;

ANALYZE products;
ANALYZE sales;
