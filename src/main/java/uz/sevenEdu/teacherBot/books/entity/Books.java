package uz.sevenEdu.teacherBot.books.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("books")
public class Books {
    @Id
    private Long id;
    private String title;
    private String author;
    private String category;        // 'digital' or 'print'
    private String description;
    private Integer price;          // in so'm, 0 = free
    private String priceLabel;      // e.g. "45,000 so'm"
    private Boolean isFree;
    private String emoji;
    private Integer coverColor1;    // ARGB int
    private Integer coverColor2;    // ARGB int
    private String pages;           // e.g. "380 bet"
    private Integer pageCount;
    private Double rating;
    private Integer reviewCount;
    private String language;
    // Bosma (print) kitoblar uchun yetkazib berish:
    // 'FREE' (tekin), 'NEGOTIABLE' (kelishiladi), 'PAID' (belgilangan summa)
    private String deliveryType;
    private Integer deliveryPrice;  // PAID bo'lsa — so'mда yetkazib berish narxi
    private String previewPages;    // JSON array string
    private String coverImage;      // yuklangan muqova rasmi yo'li
    private String images;          // qo'shimcha rasmlar (galereya) — JSON array string
    // Saytda (landing + Telegram Mini App) sotuvda/ko'rinadimi. null — eski yozuv, sotuvda deb hisoblanadi.
    private Boolean onSale;
    private Integer imageId;
    private Integer fileId;
    private String filePath;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
