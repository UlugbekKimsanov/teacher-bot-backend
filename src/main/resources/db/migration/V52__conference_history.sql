-- Konferensiya tarixi: tugagan vaqt va qatnashgan o'quvchilar.
-- Eski tugagan konferensiyalarda conference_ended_at NULL qoladi (klient "tugatilgan" deb ko'rsatadi).
ALTER TABLE course_chat_messages ADD COLUMN IF NOT EXISTS conference_ended_at TIMESTAMP;

-- Konferensiyaga qo'shilgan o'quvchilar (har foydalanuvchi bir marta; ustoz/admin hisoblanmaydi).
CREATE TABLE IF NOT EXISTS conference_participants (
    message_id BIGINT    NOT NULL REFERENCES course_chat_messages(id) ON DELETE CASCADE,
    user_id    BIGINT    NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    joined_at  TIMESTAMP NOT NULL DEFAULT NOW(),
    PRIMARY KEY (message_id, user_id)
);
