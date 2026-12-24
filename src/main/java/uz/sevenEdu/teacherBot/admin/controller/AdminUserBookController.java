package uz.sevenEdu.teacherBot.admin.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.admin.dto.UserBookAdminDto;
import uz.sevenEdu.teacherBot.books.entity.Books;
import uz.sevenEdu.teacherBot.books.entity.UserBook;
import uz.sevenEdu.teacherBot.books.repository.BooksRepository;
import uz.sevenEdu.teacherBot.books.repository.UserBookRepository;
import uz.sevenEdu.teacherBot.common.exception.BadRequestException;
import uz.sevenEdu.teacherBot.common.exception.ForbiddenException;
import uz.sevenEdu.teacherBot.common.exception.NotFoundException;
import uz.sevenEdu.teacherBot.common.exception.UnauthorizedException;
import uz.sevenEdu.teacherBot.common.response.ApiResponse;
import uz.sevenEdu.teacherBot.common.util.GuestUtil;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Foydalanuvchi akkauntiga elektron kitob berish / olib tashlash (admin).
 *
 * Kitob ilovadan tashqarida sotilganda yoki sovg'a qilinganda admin uni shu yerdan o'quvchiga
 * beradi. Yozuv xarid bilan bir xil ({@code user_books}, to'lov usuli 'admin') — kitob ilovada
 * "sotib olingan" bo'lib ochiladi va "Kutubxonam"ga tushadi. Bosma kitoblar berilmaydi
 * (ular yetkazib berish bilan sotiladi). Olib tashlanganda yozuv o'chiriladi — o'qish progressi ham.
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminUserBookController {

    private final UserRepository userRepository;
    private final BooksRepository booksRepository;
    private final UserBookRepository userBookRepository;

    /** Foydalanuvchi akkauntidagi kitoblar (oxirgi olingani birinchi). */
    @GetMapping("/users/{userId}/books")
    public Mono<ApiResponse<List<UserBookAdminDto>>> list(Authentication auth, @PathVariable Long userId) {
        return requireAdmin(auth).then(Mono.defer(() -> userBookRepository.findByUserId(userId)
                .collectList()
                .flatMap(rows -> rows.isEmpty()
                        ? Mono.just(List.<UserBookAdminDto>of())
                        : booksRepository.findAllById(rows.stream().map(UserBook::getBookId).toList())
                                .collectMap(Books::getId)
                                .map(books -> rows.stream()
                                        .sorted(Comparator.comparing(UserBook::getPurchasedAt,
                                                Comparator.nullsLast(Comparator.reverseOrder())))
                                        .map(ub -> toDto(ub, books.get(ub.getBookId())))
                                        .toList()))
                .map(ApiResponse::ok)));
    }

    /** Kitobni foydalanuvchiga beradi. Javob data: { "added": false } — kitob avvaldan bor edi. */
    @PostMapping("/users/{userId}/books/{bookId}")
    public Mono<ApiResponse<Map<String, Boolean>>> grant(Authentication auth,
                                                         @PathVariable Long userId,
                                                         @PathVariable Long bookId) {
        return requireAdmin(auth).flatMap(adminId -> Mono.zip(
                        userRepository.findById(userId)
                                .switchIfEmpty(Mono.error(new NotFoundException("Foydalanuvchi topilmadi"))),
                        booksRepository.findById(bookId)
                                .switchIfEmpty(Mono.error(new NotFoundException("Kitob topilmadi"))))
                .flatMap(found -> {
                    Books book = found.getT2();
                    if (GuestUtil.isGuest(userId) || Boolean.TRUE.equals(found.getT1().getIsGuest())) {
                        return Mono.<Boolean>error(new BadRequestException("Mehmon akkauntiga kitob berib bo'lmaydi"));
                    }
                    if ("print".equalsIgnoreCase(book.getCategory())) {
                        return Mono.<Boolean>error(new BadRequestException(
                                "Bosma kitobni akkauntga berib bo'lmaydi — faqat elektron kitob"));
                    }
                    return userBookRepository.findByUserIdAndBookId(userId, bookId)
                            .map(Optional::of)
                            .defaultIfEmpty(Optional.empty())
                            .flatMap(existing -> existing.filter(ub -> owns(ub, book)).isPresent()
                                    ? Mono.just(false)
                                    : userBookRepository.adminGrant(userId, bookId).thenReturn(true))
                            .doOnNext(added -> {
                                if (added) {
                                    log.info("Admin {} {}-kitobni {}-foydalanuvchiga berdi", adminId, bookId, userId);
                                }
                            });
                })
                .map(added -> ApiResponse.ok(
                        added ? "Kitob berildi" : "Bu kitob foydalanuvchida allaqachon bor",
                        Map.of("added", added))));
    }

    /** Kitobni foydalanuvchi akkauntidan olib tashlaydi (o'qish progressi ham o'chadi). */
    @DeleteMapping("/users/{userId}/books/{bookId}")
    public Mono<ApiResponse<Void>> revoke(Authentication auth,
                                          @PathVariable Long userId,
                                          @PathVariable Long bookId) {
        return requireAdmin(auth).flatMap(adminId -> userBookRepository.findByUserIdAndBookId(userId, bookId)
                .switchIfEmpty(Mono.error(new NotFoundException("Bu kitob foydalanuvchi akkauntida yo'q")))
                .flatMap(ub -> userBookRepository.delete(ub)
                        .doOnSuccess(v -> log.info("Admin {} {}-kitobni {}-foydalanuvchidan olib tashladi (manba: {})",
                                adminId, bookId, userId, ub.getPaymentMethod())))
                .then(Mono.just(ApiResponse.ok("Kitob olib tashlandi", (Void) null))));
    }

    /** Yozuv kitobga egalik va kutubxonada turganini bildiradimi (pullik kitobda 'free' yozuvi hisobga olinmaydi). */
    private static boolean owns(UserBook ub, Books book) {
        if (!Boolean.TRUE.equals(ub.getIsActive())) return false;
        if (Boolean.TRUE.equals(book.getIsFree())) return true;
        String pm = ub.getPaymentMethod();
        return pm != null && !"free".equalsIgnoreCase(pm);
    }

    private static UserBookAdminDto toDto(UserBook ub, Books book) {
        return UserBookAdminDto.builder()
                .bookId(ub.getBookId())
                .title(book != null ? book.getTitle() : null)
                .author(book != null ? book.getAuthor() : null)
                .category(book != null ? book.getCategory() : null)
                .isFree(book != null ? book.getIsFree() : null)
                .price(book != null ? book.getPrice() : null)
                .paymentMethod(ub.getPaymentMethod())
                .isActive(ub.getIsActive())
                .purchasedAt(ub.getPurchasedAt())
                .build();
    }

    /** Faqat ADMIN (boshqa admin endpointlari bilan bir xil); admin ID'sini qaytaradi (log uchun). */
    private Mono<Long> requireAdmin(Authentication auth) {
        if (auth == null) return Mono.error(new UnauthorizedException("Avtorizatsiya talab qilinadi"));
        Long adminId = (Long) auth.getPrincipal();
        return userRepository.findById(adminId)
                .switchIfEmpty(Mono.error(new UnauthorizedException("Avtorizatsiya talab qilinadi")))
                .flatMap(user -> user.getRole() != UserRole.ADMIN
                        ? Mono.<Long>error(new ForbiddenException("Faqat admin uchun"))
                        : Mono.just(adminId));
    }
}
