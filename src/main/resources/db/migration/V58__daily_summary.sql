-- Kunlik xulosa (mobil bosh sahifadagi "streak" bloki uchun).
-- Har o'quvchi uchun Toshkent kalendar kuni bo'yicha o'sha kungi BIRINCHI so'rovda
-- hisoblanadi va kun davomida o'zgarmasdan qaytariladi. computed_at UTC'da saqlanadi.
CREATE TABLE IF NOT EXISTS user_daily_summary (
    user_id             BIGINT    NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    summary_date        DATE      NOT NULL,
    goal_avg_percent    INT       NOT NULL,
    minutes_avg         INT       NOT NULL,
    minutes_goal        INT       NOT NULL,
    mastery_avg_percent INT,
    days_counted        INT       NOT NULL,
    lessons_counted     INT       NOT NULL,
    computed_at         TIMESTAMP NOT NULL DEFAULT (now() AT TIME ZONE 'UTC'),
    PRIMARY KEY (user_id, summary_date)
);
