package com.hassan.GrocerFlow.identity.internal;

import com.hassan.GrocerFlow.identity.AuthenticatedUser;
import com.hassan.GrocerFlow.shared.ConflictException;
import com.hassan.GrocerFlow.shared.UnauthorizedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Optional;

@Service
@Transactional(readOnly = true)
class AuthService {

    private static final String INVALID_CREDENTIALS = "Invalid credentials";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final String dummyPasswordHash;

    AuthService(
        UserRepository userRepository,
        PasswordEncoder passwordEncoder,
        JwtService jwtService
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.dummyPasswordHash = passwordEncoder.encode("grocerflow-dummy-password-for-timing-mitigation");
    }

    @Transactional
    AuthResponse register(RegisterRequest request) {
        String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
        String normalizedUsername = request.username().trim().toLowerCase(Locale.ROOT);

        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new ConflictException("An account with this email already exists");
        }
        if (userRepository.existsByUsernameIgnoreCase(normalizedUsername)) {
            throw new ConflictException("An account with this username already exists");
        }

        String passwordHash = passwordEncoder.encode(request.password());
        User user = User.createCustomer(normalizedEmail, normalizedUsername, passwordHash, request.fullName());
        User saved = userRepository.saveAndFlush(user);
        JwtService.IssuedToken token = jwtService.issueToken(saved);
        return AuthResponse.bearer(token, saved);
    }

    AuthResponse login(LoginRequest request) {
        String identifier = request.identifier().trim().toLowerCase(Locale.ROOT);
        Optional<User> candidate = identifier.contains("@")
            ? userRepository.findByEmailIgnoreCase(identifier).or(() -> userRepository.findByUsernameIgnoreCase(identifier))
            : userRepository.findByUsernameIgnoreCase(identifier).or(() -> userRepository.findByEmailIgnoreCase(identifier));

        if (candidate.isEmpty()) {
            passwordEncoder.matches(request.password(), dummyPasswordHash);
            throw new UnauthorizedException(INVALID_CREDENTIALS);
        }

        User user = candidate.get();
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new UnauthorizedException(INVALID_CREDENTIALS);
        }

        JwtService.IssuedToken token = jwtService.issueToken(user);
        return AuthResponse.bearer(token, user);
    }

    UserResponse getCurrentUser(AuthenticatedUser currentUser) {
        if (currentUser == null) {
            throw new UnauthorizedException("Authentication required");
        }
        User user = userRepository.findById(currentUser.id())
            .orElseThrow(() -> new UnauthorizedException("User account no longer exists"));
        return UserResponse.from(user);
    }
}
