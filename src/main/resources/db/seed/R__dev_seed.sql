-- Idempotent dev seed data (loaded only when 'dev' Spring profile is active)

INSERT INTO categories (name, description) VALUES
    ('Produce', 'Fresh fruits and vegetables'),
    ('Dairy & Eggs', 'Milk, cheese, yogurt, and farm eggs'),
    ('Bakery', 'Freshly baked breads and pastries')
ON CONFLICT (name) DO NOTHING;

INSERT INTO products (category_id, sku, name, description, unit_price, is_active) VALUES
    ((SELECT id FROM categories WHERE name = 'Produce'), 'SKU-APPLE-001', 'Organic Honeycrisp Apples (1kg)', 'Crisp, sweet organic apples', 4.50, true),
    ((SELECT id FROM categories WHERE name = 'Dairy & Eggs'), 'SKU-MILK-001', 'Whole Milk (1L)', 'Pasteurized farm fresh whole milk', 1.80, true),
    ((SELECT id FROM categories WHERE name = 'Dairy & Eggs'), 'SKU-EGGS-001', 'Free-Range Eggs (12-pack)', 'Large brown free-range eggs', 3.90, true),
    ((SELECT id FROM categories WHERE name = 'Bakery'), 'SKU-BREAD-001', 'Sourdough Loaf (500g)', 'Artisan country sourdough bread', 3.20, true)
ON CONFLICT (sku) DO NOTHING;

INSERT INTO stock (product_id, quantity_on_hand)
SELECT p.id, v.initial_qty
FROM (VALUES
    ('SKU-APPLE-001', 50),
    ('SKU-MILK-001', 30),
    ('SKU-EGGS-001', 40),
    ('SKU-BREAD-001', 25)
) AS v(sku, initial_qty)
JOIN products p ON p.sku = v.sku
ON CONFLICT (product_id) DO NOTHING;

INSERT INTO stock_movements (stock_id, product_id, type, quantity_delta, reference)
SELECT s.id, s.product_id, 'IN', s.quantity_on_hand, 'INIT:' || p.sku
FROM stock s
JOIN products p ON p.id = s.product_id
WHERE p.sku IN ('SKU-APPLE-001', 'SKU-MILK-001', 'SKU-EGGS-001', 'SKU-BREAD-001')
  AND s.quantity_on_hand > 0
  AND NOT EXISTS (
      SELECT 1 FROM stock_movements sm WHERE sm.reference = 'INIT:' || p.sku
  );
