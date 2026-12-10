-- Kitob saytda (landing + Telegram Mini App) sotuvda ekanligi.
-- Admin panel orqali yoqib/o'chiriladi. Mavjud kitoblar sotuvda qoladi (DEFAULT TRUE).
ALTER TABLE books ADD COLUMN IF NOT EXISTS on_sale BOOLEAN NOT NULL DEFAULT TRUE;
