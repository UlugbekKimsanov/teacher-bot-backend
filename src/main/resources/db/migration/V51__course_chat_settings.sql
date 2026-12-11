-- Kurs guruh chati sozlamalari: guruh avatari va chat fon rasmi (admin yoki kurs ustozi o'rnatadi).
CREATE TABLE IF NOT EXISTS course_chat_settings (
    course_id        BIGINT PRIMARY KEY REFERENCES courses(id) ON DELETE CASCADE,
    avatar_image     VARCHAR(500),
    background_image VARCHAR(500),
    updated_at       TIMESTAMP DEFAULT NOW()
);
