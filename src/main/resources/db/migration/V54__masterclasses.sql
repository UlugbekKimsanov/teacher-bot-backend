-- Masterklass (jonli dars): admin rejalashtiradi, boshlaydi va tugatadi; foydalanuvchilar
-- eslatma qo'yadi va Jitsi xonasiga qo'shiladi. Barcha vaqtlar UTC'da saqlanadi.
CREATE TABLE masterclasses (
    id               BIGSERIAL PRIMARY KEY,
    title            VARCHAR(200) NOT NULL,
    description      TEXT,
    language_id      BIGINT REFERENCES languages(id) ON DELETE SET NULL,
    teacher_id       BIGINT REFERENCES users(id) ON DELETE SET NULL,
    teacher_name     VARCHAR(150),
    scheduled_at     TIMESTAMP NOT NULL,
    duration_minutes INT NOT NULL DEFAULT 60,
    status           VARCHAR(20) NOT NULL DEFAULT 'SCHEDULED',
    room_url         VARCHAR(500),
    host_joined_at   TIMESTAMP,
    started_at       TIMESTAMP,
    ended_at         TIMESTAMP,
    recording_url    VARCHAR(1000),
    created_by       BIGINT,
    created_at       TIMESTAMP NOT NULL DEFAULT now(),
    updated_at       TIMESTAMP NOT NULL DEFAULT now()
);

CREATE INDEX idx_masterclasses_status ON masterclasses(status, scheduled_at);

CREATE TABLE masterclass_reminders (
    masterclass_id BIGINT NOT NULL REFERENCES masterclasses(id) ON DELETE CASCADE,
    user_id        BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at     TIMESTAMP NOT NULL DEFAULT now(),
    PRIMARY KEY (masterclass_id, user_id)
);

CREATE TABLE masterclass_participants (
    masterclass_id BIGINT NOT NULL REFERENCES masterclasses(id) ON DELETE CASCADE,
    user_id        BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    joined_at      TIMESTAMP NOT NULL DEFAULT now(),
    PRIMARY KEY (masterclass_id, user_id)
);
