INSERT INTO products (sku, name, price, stock)
SELECT 'SKU-' || lpad(g::text, 3, '0'), 'Product ' || g, g * 50000, 10000
FROM generate_series(1, 20) g
ON CONFLICT (sku) DO NOTHING;
