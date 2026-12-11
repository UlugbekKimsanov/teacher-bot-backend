-- Til kartasi (mobil "Tillar" ro'yxati) muqova rasmi — kurs kartasi kabi 16:9.
-- description — kartadagi qisqa tavsif (allaqachon mavjud ustun).
ALTER TABLE languages ADD COLUMN IF NOT EXISTS cover_image VARCHAR(500);
