-- Chat media biriktirmalari: asl (tozalangan) fayl nomi. media_path / media_type V3 da mavjud.
ALTER TABLE course_chat_messages ADD COLUMN IF NOT EXISTS media_name VARCHAR(255);
ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS media_name VARCHAR(255);
