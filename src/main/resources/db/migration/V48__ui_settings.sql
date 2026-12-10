-- Ilova ko'rinish sozlamalari (bitta qator, id=1): admin paneldan boshqariladi.
-- languages_background — mobil ilovadagi "Tillar" sahifasi fon rasmi (storage nisbiy yo'li).
CREATE TABLE IF NOT EXISTS ui_settings (
    id                   SMALLINT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    languages_background VARCHAR(500),
    updated_at           TIMESTAMP DEFAULT NOW()
);

INSERT INTO ui_settings (id) VALUES (1) ON CONFLICT (id) DO NOTHING;
