package uz.sevenEdu.teacherBot.lesson.dto;

import lombok.Builder;
import lombok.Data;
import java.util.List;

@Data @Builder
public class LessonDetailDto {
    private Long id;
    private Long courseId;
    private String title;
    private String description;
    private String coverImage;
    private String videoUrl;
    /**
     * Tejamkor (~480p) video varianti — public /files/... URL. Faqat tayyor (READY) bo'lsa
     * va fayl diskda mavjud bo'lsa, aks holda null (mijoz videoUrl'dan foydalanadi).
     */
    private String videoUrlLow;
    /** Asl video hajmi (bayt) — lokal fayl bo'lsa; tashqi URL yoki fayl yo'q bo'lsa null. */
    private Long videoSize;
    /** Tejamkor variant hajmi (bayt) yoki null. */
    private Long videoLowSize;
    /**
     * YouTube unlisted video ID. Dars tafsiloti faqat kirish huquqi borga qaytariladi
     * (premium kursda dastlabki bepul darslar yoki kurs akkauntda bo'lsa), aks holda 403.
     */
    private String youtubeId;
    private Integer orderIndex;
    private Integer durationSec;
    private boolean completed;
    private boolean locked;
    /**
     * Qulf sababi (faqat ro'yxatda): {@code PURCHASE} — kurs akkauntda bo'lishi kerak,
     * {@code PREVIOUS} — avval oldingi darsni tugatish kerak; ochiq bo'lsa null.
     */
    private String lockReason;
    /** Premium kursning bepul (sinov) darsi — kurs akkauntda bo'lmasa ham ochiq (faqat ro'yxatda). */
    private boolean preview;
    private Integer vocabScore;
    private Integer testScore;
    private Integer exerciseScore;
    private Long nextLessonId;
    /**
     * Dars tugatilgan, keyingi dars bor, lekin u kurs akkauntda bo'lmagani uchun yopiq
     * (premium kursning bepul darslari tugadi). Mijoz "Keyingi dars" o'rniga neytral xabar ko'rsatadi.
     */
    private boolean nextLessonLocked;
    private String teacherName; // kurs ustozi (video muallifi sifatida ko'rsatiladi)
    private List<VocabDto> vocabulary;
    private List<QuestionDto> questions;
    private List<ExerciseDto> exercises;
    private List<AudiobookDto> audiobooks;

    @Data @Builder
    public static class AudiobookDto {
        private Long id;
        private String title;
        private String description;
        private String url;     // audio
        private String pdfUrl;  // PDF (ixtiyoriy)
    }

    @Data @Builder
    public static class VocabDto {
        private Long id;
        private String phraseUz;
        private String phraseEn;
    }

    @Data @Builder
    public static class QuestionDto {
        private Long id;
        private String questionText;
        private String optionA;
        private String optionB;
        private String optionC;
        private String optionD;
    }

    @Data @Builder
    public static class ExerciseDto {
        private Long id;
        private String sentence;
        /** Barcha variantlar (to'g'ri javoblar + chalg'ituvchilar), vergul bilan — so'zlar banki uchun. */
        private String options;
        /** Eski mijozlar uchun: birinchi bo'shliqning to'g'ri javobi. */
        private String correctAnswer;
        private Integer orderIndex;
        /** Gapdagi '_' tartibida bo'shliqlar va ularning to'g'ri javoblari. */
        private List<ExerciseBlankDto> blanks;
    }
}
