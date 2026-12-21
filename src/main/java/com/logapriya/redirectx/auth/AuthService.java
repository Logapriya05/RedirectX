package com.logapriya.redirectx.auth;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.logapriya.redirectx.auth.AuthDtos.LoginRequest;
import com.logapriya.redirectx.auth.AuthDtos.RegisterRequest;
import com.logapriya.redirectx.auth.AuthDtos.TokenResponse;
import com.logapriya.redirectx.auth.AuthDtos.UserResponse;
import com.logapriya.redirectx.common.ApiException;

@Service
public class AuthService {

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    // Hash compared against when the email is unknown, so "no such user" and "wrong password"
    // take similar time and cannot be told apart (user-enumeration defence).
    private final String dummyHash;

    public AuthService(UserRepository users, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.dummyHash = passwordEncoder.encode("dummy-password-for-timing");
    }

    @Transactional
    public TokenResponse register(RegisterRequest req) {
        String email = req.email().trim().toLowerCase();
        if (users.findByEmailIgnoreCase(email).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "email_taken", "An account with this email already exists");
        }
        User user;
        try {
            user = users.saveAndFlush(new User(email, passwordEncoder.encode(req.password())));
        } catch (DataIntegrityViolationException race) {
            // Two concurrent registrations: the unique index decides the winner
            throw new ApiException(HttpStatus.CONFLICT, "email_taken", "An account with this email already exists");
        }
        return token(user);
    }

    @Transactional(readOnly = true)
    public TokenResponse login(LoginRequest req) {
        User user = users.findByEmailIgnoreCase(req.email().trim()).orElse(null);
        String hash = user != null ? user.getPasswordHash() : dummyHash;
        boolean matches = passwordEncoder.matches(req.password(), hash);
        if (user == null || !matches || !"ACTIVE".equals(user.getStatus())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid_credentials", "Invalid email or password");
        }
        return token(user);
    }

    private TokenResponse token(User user) {
        JwtService.IssuedToken t = jwtService.issue(user);
        return new TokenResponse(t.value(), "Bearer", t.expiresAt(), new UserResponse(user.getId(), user.getEmail(), user.getRole()));
    }
}
