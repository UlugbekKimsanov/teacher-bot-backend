package uz.sevenEdu.teacherBot.books.dto;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
public class BooksDto {
    private Long id;
    private String title;
    private String author;
    private String category;
    private String description;
    private Integer price;
    private String priceLabel;
    private Boolean isFree;
    private String emoji;
    private List<Integer> coverColors;
    private String pages;
    private Integer pageCount;
    private Double rating;
    private Integer reviewCount;
    private Integer myRating;        // joriy foydalanuvchi qo'ygan baho (0 = qo'ymagan)
    private String language;
    private String deliveryType;     // FREE | NEGOTIABLE | PAID (bosma kitoblar uchun)
    private Integer deliveryPrice;   // PAID bo'lsa — yetkazib berish narxi (so'm)
    private Boolean onSale;          // saytda sotuvda (false — sotib olib bo'lmaydi)
    private List<String> previewPages;
    private Boolean isPurchased;
    private Boolean inLibrary;
    private Integer readPage;
    private Integer totalPages;
    private Integer imageId;
    private Integer fileId;
    private String fileUrl;
    private String coverUrl;         // yuklangan muqova rasmi (to'liq URL)
    private List<String> imageUrls;  // qo'shimcha rasmlar galereyasi (to'liq URL'lar)
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
