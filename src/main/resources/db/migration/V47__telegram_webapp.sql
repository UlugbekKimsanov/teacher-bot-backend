-- Telegram Mini App (WebApp): foydalanuvchining Telegram akkaunti ID'si (initData.user.id).
-- telegram_chat_id dan ALOHIDA — u adminlarga sotuv xabarlari uchun ishlatiladi.
ALTER TABLE users ADD COLUMN IF NOT EXISTS telegram_user_id BIGINT;
CREATE UNIQUE INDEX IF NOT EXISTS ux_users_telegram_user_id
    ON users (telegram_user_id) WHERE telegram_user_id IS NOT NULL;

-- Checkout tokeni qayerdan yaratilgan: NULL — oddiy sayt, 'tg' — Telegram Mini App.
-- To'lovdan keyingi qaytish sahifasi shu bo'yicha tanlanadi (faqat oq ro'yxat qiymatlari).
ALTER TABLE checkout_tokens ADD COLUMN IF NOT EXISTS return_to VARCHAR(16);
