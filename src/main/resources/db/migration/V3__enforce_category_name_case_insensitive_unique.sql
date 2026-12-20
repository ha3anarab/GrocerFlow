-- Enforce case-insensitive uniqueness on category names at the database layer,
-- matching CategoryService.existsByNameIgnoreCase under concurrent writes.
CREATE UNIQUE INDEX uq_categories_name_lower ON categories (LOWER(name));
