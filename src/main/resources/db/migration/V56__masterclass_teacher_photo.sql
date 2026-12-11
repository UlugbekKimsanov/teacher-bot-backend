-- Masterklass ustozi rasmi (admin yuklaydi). Storage nisbiy yo'li; bo'lsa ustoz-user avataridan ustun.
ALTER TABLE masterclasses ADD COLUMN teacher_photo VARCHAR(500);
