-- "AI ustoz": dars bo'yicha o'quvchi savollari va AI (Gemini) javoblari.
-- Kunlik limit created_at (UTC kun) bo'yicha hisoblanadi. reported — o'quvchi
-- javobni noto'g'ri/nomaqbul deb belgilagan (Google Play AI kontent siyosati).
CREATE TABLE IF NOT EXISTS ai_teacher_message (
    id            BIGSERIAL    PRIMARY KEY,
    user_id       BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    lesson_id     BIGINT       NOT NULL REFERENCES lessons(id) ON DELETE CASCADE,
    question      TEXT         NOT NULL,
    answer        TEXT         NOT NULL,
    reported      BOOLEAN      NOT NULL DEFAULT FALSE,
    report_reason VARCHAR(500),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_ai_teacher_msg_user_lesson_created
    ON ai_teacher_message(user_id, lesson_id, created_at);
CREATE INDEX IF NOT EXISTS idx_ai_teacher_msg_user_created
    ON ai_teacher_message(user_id, created_at);
