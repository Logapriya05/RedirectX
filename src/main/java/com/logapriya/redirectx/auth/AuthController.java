package com.logapriya.redirectx.auth;

import java.time.Duration;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.logapriya.redirectx.auth.AuthDtos.LoginRequest;
import com.logapriya.redirectx.auth.AuthDtos.RegisterRequest;
import com.logapriya.redirectx.auth.AuthDtos.TokenResponse;
import com.logapriya.redirectx.common.AppProperties;
import com.logapriya.redirectx.common.ClientIp;
import com.logapriya.redirectx.common.RateLimiter;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final RateLimiter rateLimiter;
    private final AppProperties props;

    public AuthController(AuthService authService, RateLimiter rateLimiter, AppProperties props) {
        this.authService = authService;
        this.rateLimiter = rateLimiter;
        this.props = props;
    }

    /** Slows credential stuffing / password guessing: limit per client IP across login and register. */
    private void limit(HttpServletRequest http) {
        rateLimiter.enforce("auth", ClientIp.of(http), props.rateLimits().authPerIpPerMinute(), Duration.ofMinutes(1));
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public TokenResponse register(@Valid @RequestBody RegisterRequest req, HttpServletRequest http) {
        limit(http);
        return authService.register(req);
    }

    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest req, HttpServletRequest http) {
        limit(http);
        return authService.login(req);
    }
}
