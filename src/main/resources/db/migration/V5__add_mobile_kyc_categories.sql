-- Preserve Home Cleaning as the existing Cleaning equivalent. Never change rates or existing rows.
INSERT INTO categories(name,description)
SELECT 'Cleaning','Helper mobile work category'
WHERE NOT EXISTS (SELECT 1 FROM categories WHERE lower(trim(name)) IN ('cleaning','home cleaning'));
INSERT INTO categories(name,description)
SELECT 'Errands','Helper mobile work category'
WHERE NOT EXISTS (SELECT 1 FROM categories WHERE lower(trim(name)) IN ('errands','errand'));
INSERT INTO categories(name,description)
SELECT 'Handyman','Helper mobile work category'
WHERE NOT EXISTS (SELECT 1 FROM categories WHERE lower(trim(name)) IN ('handyman','handyman services'));
INSERT INTO categories(name,description)
SELECT 'Emergency help','Helper mobile work category'
WHERE NOT EXISTS (SELECT 1 FROM categories WHERE lower(trim(name)) IN ('emergency help','emergency assistance'));
