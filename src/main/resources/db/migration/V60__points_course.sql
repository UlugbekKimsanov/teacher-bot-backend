-- Oylik va kurs bo'yicha reyting (leaderboard) uchun: ball qaysi dars/kursdan kelganini saqlaymiz.
-- Yutuq ("Yutuq: ...") kabi kursga bog'liq bo'lmagan ballarda ikkalasi ham NULL qoladi
-- (ular faqat umumiy reytingga kiradi).
ALTER TABLE points ADD COLUMN IF NOT EXISTS lesson_id BIGINT;
ALTER TABLE points ADD COLUMN IF NOT EXISTS course_id BIGINT;

CREATE INDEX IF NOT EXISTS idx_points_course_created ON points(course_id, created_at);
CREATE INDEX IF NOT EXISTS idx_points_created        ON points(created_at);

-- Eski yozuvlar uchun taxminiy (best-effort) to'ldirish.
--
-- Evristika: dars bo'limi balli ("Test — Dars", "Mashq — Dars", "Lug'at — Dars") yozilganda
-- LessonServiceImpl avval user_lessons qatorini saqlaydi (dars shu topshiriq bilan tugasa
-- completed_at = now()), keyin ball yozadi. Shuning uchun har bir bunday ball uchun
-- o'sha o'quvchining completed_at qiymati ball vaqtidan KEYIN BO'LMAGAN va undan ko'pi bilan
-- 1 kun OLDIN bo'lgan user_lessons qatorlari nomzod; eng yaqini (eng kech completed_at) olinadi.
-- Eng yaqin vaqtda bir nechta turli dars bo'lsa (teng) — noaniq, qator o'tkazib yuboriladi.
-- Nomzod topilmagan ballar (masalan, dars hali tugamagan, yoki 1 kundan oldin tugagan dars
-- natijasi yaxshilangan) NULL qoladi va faqat umumiy reytingga kiradi.
-- Cheklov: dars tugashidan oldin topshirilgan bo'lim balli shu kuni avval tugagan boshqa darsga
-- (odatda o'sha kursning oldingi darsi) bog'lanishi mumkin — kurs reytingi uchun xato kichik.
--
-- Idempotent: faqat lesson_id va course_id ikkalasi NULL bo'lgan qatorlar yangilanadi.
-- Tire belgisi kodlash muammosiz bo'lishi uchun chr(8212) (U+2014 "—") ishlatilgan.
WITH cand AS (
    SELECT p.id        AS point_id,
           ul.lesson_id AS lesson_id,
           l.course_id AS course_id,
           RANK() OVER (PARTITION BY p.id
                        ORDER BY abs(extract(epoch FROM (ul.completed_at - p.created_at)))) AS rnk
    FROM points p
    JOIN user_lessons ul ON ul.user_id = p.user_id
    JOIN lessons l       ON l.id = ul.lesson_id
    WHERE p.lesson_id IS NULL
      AND p.course_id IS NULL
      AND p.created_at IS NOT NULL
      AND p.activity IN ('Test '    || chr(8212) || ' Dars',
                         'Mashq '   || chr(8212) || ' Dars',
                         'Lug''at ' || chr(8212) || ' Dars')
      AND ul.completed_at IS NOT NULL
      -- ball dars tugashidan oldin ham, keyin ham yozilishi mumkin: ±1 kun ichidagi eng yaqin
      AND ul.completed_at BETWEEN p.created_at - INTERVAL '1 day' AND p.created_at + INTERVAL '1 day'
),
best AS (
    SELECT point_id, MIN(lesson_id) AS lesson_id, MIN(course_id) AS course_id
    FROM cand
    WHERE rnk = 1
    GROUP BY point_id
    HAVING COUNT(*) = 1
)
UPDATE points p
SET lesson_id = b.lesson_id,
    course_id = b.course_id
FROM best b
WHERE p.id = b.point_id
  AND p.lesson_id IS NULL
  AND p.course_id IS NULL;
