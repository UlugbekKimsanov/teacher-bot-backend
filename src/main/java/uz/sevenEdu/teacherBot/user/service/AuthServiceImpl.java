package uz.sevenEdu.teacherBot.user.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import uz.sevenEdu.teacherBot.user.dto.*;
import uz.sevenEdu.teacherBot.user.entity.BaseUser;
import uz.sevenEdu.teacherBot.user.enums.UserRole;
import uz.sevenEdu.teacherBot.user.repository.UserRepository;
import uz.sevenEdu.teacherBot.user.security.JwtUtil;
import uz.sevenEdu.teacherBot.user.util.PhoneNumberUtil;
import uz.sevenEdu.teacherBot.common.exception.BadRequestException;
import uz.sevenEdu.teacherBot.common.exception.UnauthorizedException;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final OtpService otpService;
    private final EskizSmsService eskizSmsService;
    private final ReactiveStringRedisTemplate redisTemplate;
    private final GoogleIdentityVerifier googleIdentityVerifier;

    private static final String PHONE_OTP_PREFIX = "phone_otp:";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    @Override
    public Mono<Void> sendOtp(String email, boolean isLogin) {
        return otpService.sendOtp(email, isLogin);
    }

    @Override
    public Mono<AuthResponse> register(RegisterRequest request) {
        String normalizedPhone = PhoneNumberUtil.normalizeUzbekPhone(request.getPhone());
        String phoneDigits = PhoneNumberUtil.digits(normalizedPhone);

        return otpService.verifyOtp(request.getEmail(), request.getOtpCode())
                .then(userRepository.existsByPhoneDigits(phoneDigits))
                .flatMap(exists -> {
                    if (exists) return Mono.error(new BadRequestException("Bu telefon raqam allaqachon ro'yxatdan o'tgan"));
                    BaseUser user = BaseUser.builder()
                            .firstName(request.getFirstName())
                            .lastName(request.getLastName())
                            .email(request.getEmail())
                            .phone(normalizedPhone)
                            .password(passwordEncoder.encode(request.getPassword()))
                            .role(UserRole.STUDENT)
                            .createdAt(LocalDateTime.now())
                            .build();
                    return userRepository.save(user);
                })
                .map(user -> toAuthResponse(user, true));
    }

    @Override
    public Mono<AuthResponse> login(LoginRequest request) {
        return userRepository.findByEmail(request.getEmail())
                .switchIfEmpty(Mono.error(new UnauthorizedException("Email yoki parol noto'g'ri")))
                .flatMap(user -> {
                    if (request.isMobile()) {
                        return otpService.verifyOtp(request.getEmail(), request.getPassword())
                                .thenReturn(user);
                    } else {
                        if (!passwordEncoder.matches(request.getPassword(), user.getPassword())) {
                            return Mono.error(new UnauthorizedException("Email yoki parol noto'g'ri"));
                        }
                        return Mono.just(user);
                    }
                })
                .map(user -> toAuthResponse(user, request.isMobile()));
    }

    @Override
    public Mono<AuthResponse> googleAuth(GoogleAuthRequest request) {
        return googleIdentityVerifier.verify(request.getIdToken())
                .flatMap(identity -> userRepository.findByGoogleSubject(identity.subject())
                        .switchIfEmpty(Mono.defer(() -> findOrCreateGoogleUser(identity))))
                .map(user -> toAuthResponse(user, true));
    }

    private Mono<BaseUser> findOrCreateGoogleUser(GoogleIdentityVerifier.GoogleIdentity identity) {
        return userRepository.findByEmailIgnoreCase(identity.email())
                .flatMap(user -> {
                    if (user.getGoogleSubject() != null
                            && !user.getGoogleSubject().equals(identity.subject())) {
                        return Mono.error(new UnauthorizedException(
                                "Bu email boshqa Google hisobiga bog'langan"));
                    }

                    user.setGoogleSubject(identity.subject());
                    if (user.getFirstName() == null || user.getFirstName().isBlank()) {
                        user.setFirstName(identity.firstName());
                    }
                    if (user.getLastName() == null || user.getLastName().isBlank()) {
                        user.setLastName(identity.lastName());
                    }
                    return userRepository.save(user);
                })
                .switchIfEmpty(Mono.defer(() -> userRepository.save(BaseUser.builder()
                        .firstName(identity.firstName())
                        .lastName(identity.lastName())
                        .email(identity.email())
                        .googleSubject(identity.subject())
                        .password(passwordEncoder.encode(java.util.UUID.randomUUID().toString()))
                        .role(UserRole.STUDENT)
                        .createdAt(LocalDateTime.now())
                        .build())));
    }

    @Override
    public Mono<Void> sendPhoneOtp(String phone, boolean isLogin) {
        String normalizedPhone = PhoneNumberUtil.normalizeUzbekPhone(phone);
        String phoneDigits = PhoneNumberUtil.digits(normalizedPhone);

        Mono<Boolean> check = isLogin
                ? userRepository.existsByPhoneDigits(phoneDigits)
                    .flatMap(exists -> exists ? Mono.just(true) : Mono.error(new BadRequestException("Bu telefon raqam ro'yxatdan o'tmagan!")))
                : userRepository.existsByPhoneDigits(phoneDigits)
                    .flatMap(exists -> exists ? Mono.error(new BadRequestException("Bu telefon raqam allaqachon ro'yxatdan o'tgan!")) : Mono.just(true));

        return check.flatMap(ok -> {
            String otpCode = generateOtp();
            String message = "OAZIS tasdiqlash kodi: " + otpCode;

            return redisTemplate.opsForValue()
                    .set(PHONE_OTP_PREFIX + normalizedPhone, otpCode, Duration.ofMinutes(5))
                    .then(eskizSmsService.sendSms(normalizedPhone, message));
        });
    }

    @Override
    public Mono<AuthResponse> phoneLogin(LoginRequest request) {
        String normalizedPhone = PhoneNumberUtil.normalizeUzbekPhone(request.getEmail()); // phone is passed in email field
        String phoneDigits = PhoneNumberUtil.digits(normalizedPhone);
        String otpCode = request.getPassword();

        return redisTemplate.opsForValue().get(PHONE_OTP_PREFIX + normalizedPhone)
                .switchIfEmpty(Mono.error(new BadRequestException("SMS kod topilmadi yoki muddati o'tgan")))
                .flatMap(storedOtp -> {
                    if (!storedOtp.equals(otpCode)) {
                        return Mono.error(new BadRequestException("SMS kod noto'g'ri"));
                    }
                    return redisTemplate.delete(PHONE_OTP_PREFIX + normalizedPhone)
                            .then(userRepository.findByPhoneDigits(phoneDigits));
                })
                .switchIfEmpty(Mono.error(new UnauthorizedException("Foydalanuvchi topilmadi")))
                .map(user -> toAuthResponse(user, true));
    }

    @Override
    public Mono<AuthResponse> guestLogin() {
        return userRepository.findById(uz.sevenEdu.teacherBot.common.util.GuestUtil.GUEST_USER_ID)
                .switchIfEmpty(Mono.error(new UnauthorizedException("Mehmon profili topilmadi")))
                .map(user -> toAuthResponse(user, true));
    }

    @Override
    public Mono<AuthResponse> issueWebSession(Long userId) {
        return userRepository.findById(userId)
                .switchIfEmpty(Mono.error(new uz.sevenEdu.teacherBot.common.exception.NotFoundException("Foydalanuvchi topilmadi")))
                .flatMap(user -> Boolean.TRUE.equals(user.getIsGuest())
                        ? Mono.<AuthResponse>error(new uz.sevenEdu.teacherBot.common.exception.BadRequestException("Mehmon hisobi bilan saytga kirib bo'lmaydi"))
                        : Mono.just(toAuthResponse(user, false)));
    }

    @Override
    public AuthResponse authResponseFor(BaseUser user, boolean isMobile) {
        return toAuthResponse(user, isMobile);
    }

    private AuthResponse toAuthResponse(BaseUser user, boolean isMobile) {
        String token = jwtUtil.generateToken(user.getId(), user.getPhone(), user.getRole(), isMobile);
        return AuthResponse.builder()
                .id(user.getId())
                .firstName(user.getFirstName())
                .lastName(user.getLastName())
                .email(user.getEmail())
                .phone(user.getPhone())
                .role(user.getRole())
                .token(token)
                .isGuest(Boolean.TRUE.equals(user.getIsGuest()))
                .isDefault(Boolean.TRUE.equals(user.getIsDefault()))
                .avatarUrl(AuthResponse.publicAvatar(user.getAvatarUrl()))
                .build();
    }

    private String generateOtp() {
        return String.format("%05d", SECURE_RANDOM.nextInt(100000));
    }
}
