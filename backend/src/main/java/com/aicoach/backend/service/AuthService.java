package com.aicoach.backend.service;

import com.aicoach.backend.entity.UserEntity;
import com.aicoach.backend.repository.UserRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
public class AuthService {

    // 관리자 이메일을 일반 회원가입에서 사용하지 못하도록 보호
    @Value("${AICOACH_ADMIN_EMAIL:}")
    private String adminEmail;

    private final UserRepository userRepository;

    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    public AuthService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    // ==========================================
    // 요청 및 응답 객체
    // ==========================================

    public record SignupRequest(
            String email,
            String password,
            String nickname) {
    }

    public record LoginRequest(
            String email,
            String password) {
    }

    public record UserResponse(
            Long id,
            String email,
            String nickname,
            @com.fasterxml.jackson.annotation.JsonProperty("isAdmin") boolean isAdmin) {
    }

    // ==========================================
    // 회원가입
    // ==========================================

    public UserResponse signup(SignupRequest request) {

        if (request == null) {

            throw badRequest(
                    "회원가입 정보를 입력해 주세요.");
        }

        String email = normalizeEmail(request.email());

        String password = request.password();

        String nickname = request.nickname() == null
                ? ""
                : request.nickname().trim();

        // 이메일 형식 및 길이 검증
        if (!validEmail(email)) {

            throw badRequest(
                    "올바른 이메일을 입력해 주세요.");
        }

        // 관리자 이메일 일반 회원가입 차단
        if (adminEmail != null
                && !adminEmail.isBlank()
                && adminEmail.trim().equalsIgnoreCase(email)) {

            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "사용할 수 없는 이메일입니다.");
        }

        // BCrypt 최대 72바이트 제한 검증
        if (password == null
                || password.length() < 8
                || password.getBytes(
                        StandardCharsets.UTF_8).length > 72) {

            throw badRequest(
                    "비밀번호는 8자 이상, 72바이트 이하로 입력해 주세요.");
        }

        // 닉네임 검증
        if (nickname.length() < 2
                || nickname.length() > 30) {

            throw badRequest(
                    "닉네임은 2~30자로 입력해 주세요.");
        }

        // 이메일 중복 검사
        if (userRepository.existsByEmail(email)) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "이미 가입된 이메일입니다.");
        }

        // 일반 회원가입은 항상 USER 권한으로 생성
        UserEntity user = new UserEntity(
                email,
                passwordEncoder.encode(password),
                nickname);

        try {

            return toResponse(
                    userRepository.saveAndFlush(user));

        } catch (DataIntegrityViolationException e) {

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "이미 가입된 이메일이거나 저장할 수 없는 정보입니다.");
        }
    }

    // ==========================================
    // 로그인
    // ==========================================

    public UserResponse login(LoginRequest request) {

        if (request == null
                || request.email() == null
                || request.password() == null) {

            throw unauthorized();
        }

        String email = normalizeEmail(request.email());

        String password = request.password();

        // 과도하게 긴 로그인 입력값 차단
        if (email.isBlank()
                || email.length() > 255
                || password.isEmpty()
                || password.getBytes(
                        StandardCharsets.UTF_8).length > 72) {

            throw unauthorized();
        }

        UserEntity user = userRepository
                .findByEmail(email)
                .orElseThrow(this::unauthorized);

        // 비밀번호 확인
        if (!passwordEncoder.matches(
                password,
                user.getPasswordHash())) {

            throw unauthorized();
        }

        return toResponse(user);
    }

    // ==========================================
    // 현재 로그인 사용자 조회
    // ==========================================

    public UserResponse getUser(Long id) {

        if (id == null) {
            throw unauthorized();
        }

        UserEntity user = userRepository
                .findById(id)
                .orElseThrow(this::unauthorized);

        return toResponse(user);
    }

    // ==========================================
    // DB 기반 관리자 권한 검사
    // ==========================================

    public boolean isAdmin(Long userId) {

        if (userId == null) {
            return false;
        }

        return userRepository
                .findById(userId)
                .map(user -> user.getRole() == UserEntity.Role.ADMIN)
                .orElse(false);
    }

    // ==========================================
    // 공통 처리
    // ==========================================

    private UserResponse toResponse(UserEntity user) {

        return new UserResponse(
                user.getId(),
                user.getEmail(),
                user.getNickname(),
                user.getRole() == UserEntity.Role.ADMIN);
    }

    static boolean validEmail(String email) {
        return email.length() <= 255 && EMAIL_PATTERN.matcher(email).matches();
    }

    static String normalizeEmail(String email) {

        return email == null
                ? ""
                : email.trim().toLowerCase(Locale.ROOT);
    }

    private ResponseStatusException badRequest(
            String message) {

        return new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                message);
    }

    private ResponseStatusException unauthorized() {

        return new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "이메일 또는 비밀번호가 올바르지 않습니다.");
    }
}