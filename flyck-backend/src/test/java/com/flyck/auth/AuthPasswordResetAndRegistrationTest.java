package com.flyck.auth;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.flyck.auth.controller.AuthController;
import com.flyck.auth.dto.ForgotPasswordRequest;
import com.flyck.auth.dto.RegisterRequest;
import com.flyck.auth.entity.PasswordResetToken;
import com.flyck.auth.entity.User;
import com.flyck.auth.entity.User.Role;
import com.flyck.auth.repository.PasswordResetTokenRepository;
import com.flyck.auth.repository.PickerProfileRepository;
import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.auth.repository.UserRepository;
import com.flyck.auth.security.AuthRateLimiter;
import com.flyck.auth.security.JwtService;
import com.flyck.auth.security.TokenRevocationService;
import com.flyck.auth.service.AuthService;
import com.flyck.auth.service.AuthService.AuthTokens;
import com.flyck.notification.FlyckMailService;

class AuthPasswordResetAndRegistrationTest {

    private static final class Fixture {
        final UserRepository userRepo = Mockito.mock(UserRepository.class);
        final PickerProfileRepository pickerRepo = Mockito.mock(PickerProfileRepository.class);
        final RiderProfileRepository riderRepo = Mockito.mock(RiderProfileRepository.class);
        final PasswordEncoder passwordEncoder = Mockito.mock(PasswordEncoder.class);
        final JwtService jwtService = Mockito.mock(JwtService.class);
        final TokenRevocationService tokenRevocationService = Mockito.mock(TokenRevocationService.class);
        final PasswordResetTokenRepository resetRepo = Mockito.mock(PasswordResetTokenRepository.class);
        final FlyckMailService mailService = Mockito.mock(FlyckMailService.class);
        final AuthService service = new AuthService(
                userRepo, pickerRepo, riderRepo, passwordEncoder, jwtService,
                tokenRevocationService, resetRepo, mailService);

        Fixture() {
            Mockito.when(userRepo.save(Mockito.any(User.class))).thenAnswer(inv -> inv.getArgument(0));
            Mockito.when(resetRepo.save(Mockito.any(PasswordResetToken.class)))
                    .thenAnswer(inv -> inv.getArgument(0));
        }
    }

    @Test
    void forgotPasswordStoresOnlySha256HashWith30MinuteExpiryAndMailsRawToken() {
        Fixture fx = new Fixture();
        User user = User.builder()
                .id(7L).name("Asha").email("asha@flyck.dev").phone("9999999999")
                .passwordHash("old").role(Role.CUSTOMER).active(true).build();
        Mockito.when(fx.userRepo.findByEmailIgnoreCase("asha@flyck.dev"))
                .thenReturn(Optional.of(user));

        LocalDateTime before = LocalDateTime.now();
        fx.service.requestPasswordReset("  asha@flyck.dev  ");
        LocalDateTime after = LocalDateTime.now();

        ArgumentCaptor<PasswordResetToken> tokenCap = ArgumentCaptor.forClass(PasswordResetToken.class);
        Mockito.verify(fx.resetRepo).save(tokenCap.capture());
        ArgumentCaptor<String> rawCap = ArgumentCaptor.forClass(String.class);
        Mockito.verify(fx.mailService).sendPasswordReset(
                Mockito.eq("asha@flyck.dev"), rawCap.capture());

        String rawToken = rawCap.getValue();
        PasswordResetToken saved = tokenCap.getValue();
        assertThat(rawToken).isNotBlank();
        assertThat(saved.getUserId()).isEqualTo(7L);
        assertThat(saved.getTokenHash()).hasSize(64).isNotEqualTo(rawToken);
        assertThat(saved.getTokenHash()).isEqualTo(AuthService.hashResetToken(rawToken));
        assertThat(saved.getUsedAt()).isNull();
        assertThat(saved.getExpiresAt())
                .isAfterOrEqualTo(before.plusMinutes(30))
                .isBeforeOrEqualTo(after.plusMinutes(30));
    }

    @Test
    void forgotPasswordUnknownOrInactiveEmailIsSilentWithNoTokenStoredOrMailed() {
        Fixture fx = new Fixture();
        Mockito.when(fx.userRepo.findByEmailIgnoreCase("nobody@flyck.dev"))
                .thenReturn(Optional.empty());
        User inactive = User.builder()
                .id(8L).name("Old").email("old@flyck.dev").phone("8888888888")
                .passwordHash("old").role(Role.CUSTOMER).active(false).build();
        Mockito.when(fx.userRepo.findByEmailIgnoreCase("old@flyck.dev"))
                .thenReturn(Optional.of(inactive));

        fx.service.requestPasswordReset("nobody@flyck.dev");
        fx.service.requestPasswordReset("old@flyck.dev");
        fx.service.requestPasswordReset("   ");

        Mockito.verify(fx.resetRepo, Mockito.never()).save(Mockito.any());
        Mockito.verify(fx.mailService, Mockito.never()).sendPasswordReset(Mockito.anyString(), Mockito.anyString());
    }

    @Test
    void resetPasswordConsumesTokenOnceUpdatesHashAndBumpsTokenVersion() {
        Fixture fx = new Fixture();
        String rawToken = "raw-reset-token-single-use";
        String tokenHash = AuthService.hashResetToken(rawToken);
        User user = User.builder()
                .id(7L).name("Asha").email("asha@flyck.dev").phone("9999999999")
                .passwordHash("old-hash").role(Role.CUSTOMER).active(true).build();
        PasswordResetToken token = PasswordResetToken.builder()
                .id(3L).userId(7L).tokenHash(tokenHash)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();
        Mockito.when(fx.resetRepo.findByTokenHash(tokenHash)).thenReturn(Optional.of(token));
        Mockito.when(fx.resetRepo.markUsedIfUnused(Mockito.eq(3L), Mockito.any(LocalDateTime.class)))
                .thenReturn(1);
        Mockito.when(fx.userRepo.findById(7L)).thenReturn(Optional.of(user));
        Mockito.when(fx.passwordEncoder.encode("newpassword1")).thenReturn("new-hash");

        fx.service.resetPassword(rawToken, "newpassword1");

        Mockito.verify(fx.resetRepo).markUsedIfUnused(Mockito.eq(3L), Mockito.any(LocalDateTime.class));
        Mockito.verify(fx.userRepo).save(user);
        Mockito.verify(fx.tokenRevocationService).bumpTokenVersion(7L);
        assertThat(user.getPasswordHash()).isEqualTo("new-hash");
    }

    @Test
    void resetPasswordRejectsExpiredOrAlreadyUsedTokenWithoutUpdatingUser() {
        Fixture fx = new Fixture();
        String rawToken = "raw-expired-or-used";
        String tokenHash = AuthService.hashResetToken(rawToken);
        LocalDateTime now = LocalDateTime.now();
        PasswordResetToken expired = PasswordResetToken.builder()
                .id(4L).userId(7L).tokenHash(tokenHash)
                .expiresAt(now.minusMinutes(1)).build();
        PasswordResetToken used = PasswordResetToken.builder()
                .id(5L).userId(7L).tokenHash(tokenHash)
                .expiresAt(now.plusMinutes(10)).usedAt(now.minusMinutes(2)).build();
        Mockito.when(fx.resetRepo.findByTokenHash(tokenHash))
                .thenReturn(Optional.of(expired), Optional.of(used));

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> fx.service.resetPassword(rawToken, "newpassword1"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Invalid or expired")
                    .hasMessageNotContaining(rawToken);
        }

        Mockito.verify(fx.resetRepo, Mockito.never())
                .markUsedIfUnused(Mockito.anyLong(), Mockito.any(LocalDateTime.class));
        Mockito.verify(fx.userRepo, Mockito.never()).save(Mockito.any());
        Mockito.verify(fx.tokenRevocationService, Mockito.never()).bumpTokenVersion(Mockito.any());
    }

    @Test
    void resetPasswordRejectsConcurrentReplayWhenAtomicMarkUpdatedNoRow() {
        Fixture fx = new Fixture();
        String rawToken = "raw-race-token";
        String tokenHash = AuthService.hashResetToken(rawToken);
        PasswordResetToken token = PasswordResetToken.builder()
                .id(6L).userId(7L).tokenHash(tokenHash)
                .expiresAt(LocalDateTime.now().plusMinutes(10)).build();
        Mockito.when(fx.resetRepo.findByTokenHash(tokenHash)).thenReturn(Optional.of(token));
        Mockito.when(fx.resetRepo.markUsedIfUnused(Mockito.eq(6L), Mockito.any(LocalDateTime.class)))
                .thenReturn(0);

        assertThatThrownBy(() -> fx.service.resetPassword(rawToken, "newpassword1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid or expired");

        Mockito.verify(fx.resetRepo).markUsedIfUnused(Mockito.eq(6L), Mockito.any(LocalDateTime.class));
        Mockito.verify(fx.userRepo, Mockito.never()).save(Mockito.any());
        Mockito.verify(fx.tokenRevocationService, Mockito.never()).bumpTokenVersion(Mockito.any());
    }

    @Test
    void forgotPasswordControllerReturnsGenericBodyWithoutToken() {
        Fixture fx = new Fixture();
        AuthRateLimiter limiter = Mockito.mock(AuthRateLimiter.class);
        JwtService jwt = Mockito.mock(JwtService.class);
        AuthController controller = new AuthController(fx.service, limiter, jwt);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.5");

        ResponseEntity<?> response = controller.forgotPassword(
                new ForgotPasswordRequest("unknown@flyck.dev"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getBody();
        assertThat(body).containsOnlyKeys("message");
        assertThat(String.valueOf(body.get("message")))
                .containsIgnoringCase("if an account exists")
                .doesNotContain("token=");
        Mockito.verify(limiter).enforce(Mockito.eq("forgot-password"),
                Mockito.anyString(), Mockito.eq(5), Mockito.eq(900), Mockito.anyString());
        Mockito.verify(fx.mailService, Mockito.never())
                .sendPasswordReset(Mockito.anyString(), Mockito.anyString());
    }

    @Test
    void publicRegistrationAlwaysForcesCustomerRoleIgnoringClientRole() {
        Fixture fx = new Fixture();
        Mockito.when(fx.userRepo.existsByEmailOrPhone("asha@flyck.dev", "9999999999"))
                .thenReturn(false);
        Mockito.when(fx.passwordEncoder.encode("password123")).thenReturn("bcrypt-hash");
        Mockito.when(fx.userRepo.save(Mockito.any(User.class))).thenAnswer(inv -> {
            User user = inv.getArgument(0);
            user.setId(42L);
            return user;
        });
        Mockito.when(fx.jwtService.generateAccessToken(Mockito.any(User.class), Mockito.isNull()))
                .thenReturn("access-token");
        Mockito.when(fx.jwtService.generateRefreshToken(Mockito.any(User.class), Mockito.isNull()))
                .thenReturn("refresh-token");

        RegisterRequest malicious = new RegisterRequest(
                "Asha", "asha@flyck.dev", "9999999999", "password123",
                Role.ADMIN, 9L, "DL-01-AB-1234");
        AuthTokens tokens = fx.service.registerWithRefresh(malicious);

        ArgumentCaptor<User> userCap = ArgumentCaptor.forClass(User.class);
        Mockito.verify(fx.userRepo).save(userCap.capture());
        assertThat(userCap.getValue().getRole()).isEqualTo(Role.CUSTOMER);
        assertThat(tokens.response().role()).isEqualTo(Role.CUSTOMER);
        assertThat(tokens.response().userId()).isEqualTo(42L);
        assertThat(tokens.response().assignedStoreId()).isNull();
        assertThat(tokens.refreshToken()).isEqualTo("refresh-token");
        Mockito.verify(fx.pickerRepo, Mockito.never()).save(Mockito.any());
        Mockito.verify(fx.riderRepo, Mockito.never()).save(Mockito.any());
    }

    @Test
    void logoutRevokesAccessJtiAndBumpsUserTokenVersion() {
        Fixture fx = new Fixture();
        Date expiry = new Date(System.currentTimeMillis() + Duration.ofMinutes(5).toMillis());

        fx.service.logout(7L, "jti-access-1", expiry, "refresh-token");

        Mockito.verify(fx.tokenRevocationService).revokeJti(
                Mockito.eq("jti-access-1"),
                Mockito.argThat(ttl -> ttl != null && !ttl.isNegative() && !ttl.isZero()));
        Mockito.verify(fx.tokenRevocationService).bumpTokenVersion(7L);
    }
}
