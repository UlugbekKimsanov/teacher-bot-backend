-- Ustoz konferensiyaga kirgan vaqt: o'quvchilarning "Qo'shilish" tugmasi shundan keyin ochiladi
-- (ustoz doim birinchi kiradi => Jitsi'da birinchi kirgan moderator bo'ladi).
ALTER TABLE course_chat_messages ADD COLUMN IF NOT EXISTS conference_host_joined_at TIMESTAMP;
