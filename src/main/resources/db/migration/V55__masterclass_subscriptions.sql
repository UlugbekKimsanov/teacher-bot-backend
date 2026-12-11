-- Masterklass obunasi (faqat saytda sotiladi). Faol = expires_at > now (UTC).
-- Qayta sotib olish/berish muddatni UZAYTIRADI: starts_at = max(now, oxirgi expires_at).
CREATE TABLE masterclass_subscriptions (
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    starts_at   TIMESTAMP NOT NULL,
    expires_at  TIMESTAMP NOT NULL,
    source      VARCHAR(20) NOT NULL,          -- PAYMENT | ADMIN
    order_ref   VARCHAR(100),                  -- PAYMENT: orders.id
    created_by  BIGINT,
    created_at  TIMESTAMP NOT NULL DEFAULT now()
);

CREATE INDEX idx_masterclass_subscriptions_user ON masterclass_subscriptions(user_id, expires_at);

-- Webhook qayta kelsa ham bitta buyurtma uchun bitta obuna yozuvi (idempotentlik)
CREATE UNIQUE INDEX uq_masterclass_subscriptions_order_ref
    ON masterclass_subscriptions(order_ref) WHERE order_ref IS NOT NULL;

-- Yangi mahsulot turi nomlari uchun ustunlar kengaytiriladi (faqat kengaytirish — mavjud
-- 'COURSE'/'BOOK' va 'course'/'book' qiymatlariga ta'sir qilmaydi):
--   orders.product_type          = 'MASTERCLASS_SUBSCRIPTION'
--   checkout_tokens.product_type = 'mksub' (product_id = orders.id)
ALTER TABLE orders ALTER COLUMN product_type TYPE VARCHAR(40);
ALTER TABLE checkout_tokens ALTER COLUMN product_type TYPE VARCHAR(40);
