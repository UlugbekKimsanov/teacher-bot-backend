package uz.sevenEdu.teacherBot.books.repository;

import org.springframework.data.r2dbc.repository.Modifying;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.books.entity.UserBook;

@Repository
public interface UserBookRepository extends ReactiveCrudRepository<UserBook, Long> {
    Mono<Boolean> existsByUserIdAndBookId(Long userId, Long bookId);
    Mono<UserBook> findByUserIdAndBookId(Long userId, Long bookId);
    Flux<UserBook> findByUserId(Long userId);
    Flux<UserBook> findByUserIdAndIsActive(Long userId, Boolean isActive);

    @Modifying
    @Query("UPDATE user_books SET is_active = :active WHERE user_id = :userId AND book_id = :bookId")
    Mono<Void> setActive(Long userId, Long bookId, boolean active);

    @Modifying
    @Query("UPDATE user_books SET read_page = :readPage, total_pages = :totalPages WHERE user_id = :userId AND book_id = :bookId")
    Mono<Void> updateProgress(Long userId, Long bookId, int readPage, int totalPages);

    /**
     * Admin kitobni foydalanuvchiga beradi. Yozuv bo'lmasa yaratiladi ('admin'); bor bo'lsa
     * kutubxonaga qaytariladi, to'lov usuli bo'sh yoki 'free' bo'lsa 'admin' qilinadi
     * (pullik kitob uchun 'free' yozuvi egalik hisoblanmaydi — BooksService.addToLibrary).
     */
    @Modifying
    @Query("INSERT INTO user_books (user_id, book_id, payment_method, is_active, purchased_at) "
            + "VALUES (:userId, :bookId, 'admin', TRUE, NOW()) "
            + "ON CONFLICT (user_id, book_id) DO UPDATE SET is_active = TRUE, "
            + "payment_method = CASE WHEN user_books.payment_method IS NULL OR user_books.payment_method = 'free' "
            + "THEN 'admin' ELSE user_books.payment_method END")
    Mono<Integer> adminGrant(Long userId, Long bookId);
}
