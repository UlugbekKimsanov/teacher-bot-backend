-- Til uchun mavzu rangi (#RRGGBB). NULL — standart ko'rinish.
ALTER TABLE languages ADD COLUMN IF NOT EXISTS theme_color VARCHAR(7);
