-- Ensure at most one open-ended rate per category
CREATE UNIQUE INDEX IF NOT EXISTS uq_category_rates_single_open_rate
    ON category_rates (category_id)
    WHERE effective_to IS NULL;

-- Enforce case-insensitive uniqueness on category names
CREATE UNIQUE INDEX IF NOT EXISTS uq_categories_name_lower
    ON categories (lower(name));
