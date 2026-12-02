package com.yejun.ticketreservation.security;

import com.yejun.ticketreservation.domain.RefreshToken;
import com.yejun.ticketreservation.domain.Role;
import com.yejun.ticketreservation.domain.User;
import com.yejun.ticketreservation.repository.RefreshTokenRepository;
import com.yejun.ticketreservation.support.SecurityIntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AuthenticationTest extends SecurityIntegrationTestSupport {

    @Autowired JwtDecoder jwtDecoder;
    @Autowired JwtEncoder jwtEncoder;
    @Autowired RefreshTokenRepository refreshTokenRepository;
    @Value("${app.jwt.issuer}") String issuer;
    @Value("${app.jwt.access-token-expiration}") long accessTokenExpiration;

    @Test
    void loginReturnsValidSignedAccessTokenAndStoresOnlyRefreshTokenHash() throws Exception {
        User user = createUser(Role.USER);
        Response response = loginRequest(user.getEmail(), PASSWORD);
        response.expect(200);
        Tokens tokens = tokens(response);
        assertThat(response.json().path("tokenType").asText()).isEqualTo("Bearer");
        assertThat(response.json().path("expiresIn").asLong()).isEqualTo(accessTokenExpiration);

        Jwt jwt = jwtDecoder.decode(tokens.accessToken());
        assertThat(jwt.getSubject()).isEqualTo(user.getId().toString());
        assertThat(jwt.getClaimAsString("role")).isEqualTo("USER");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo(issuer);
        assertThat(jwt.getExpiresAt()).isAfter(Instant.now());
        assertThat(jwt.getExpiresAt()).isEqualTo(jwt.getIssuedAt().plusSeconds(accessTokenExpiration));
        assertThat(revoked(tokens.refreshToken())).isFalse();
        assertThat(activeRefreshTokenCount(user.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from refresh_token where user_id = ? and token_hash = ?",
                Long.class, user.getId(), tokens.refreshToken())).isZero();
        request("GET", "/users/" + user.getId(), tokens.accessToken(), null).expect(200);
    }

    @Test
    void invalidCredentialsDoNotIssueRefreshTokens() throws Exception {
        User user = createUser(Role.USER);
        loginRequest(user.getEmail(), "WrongPassword123!").expect(401);
        loginRequest(nextEmail(), PASSWORD).expect(401);
        assertThat(activeRefreshTokenCount(user.getId())).isZero();
    }

    @Test
    void tamperedExpiredAndWrongIssuerAccessTokensAreRejected() throws Exception {
        User user = createUser(Role.USER);
        String accessToken = login(user).accessToken();
        String[] parts = accessToken.split("\\.");
        assertThat(parts).hasSize(3);
        char replacement = parts[2].charAt(0) == 'A' ? 'B' : 'A';
        String tampered = parts[0] + "." + parts[1] + "." + replacement + parts[2].substring(1);
        Instant now = Instant.now();
        String path = "/users/" + user.getId();
        request("GET", path, tampered, null).expect(401);
        request("GET", path, signedToken(user, issuer, now.minusSeconds(600), now.minusSeconds(120)), null).expect(401);
        request("GET", path, signedToken(user, "wrong-issuer", now, now.plusSeconds(300)), null).expect(401);
    }

    @Test
    void refreshRotatesTokenRejectsReuseAndUsesCurrentRole() throws Exception {
        User user = createUser(Role.USER);
        Tokens original = login(user);
        user.setRole(Role.ADMIN);
        userRepository.saveAndFlush(user);

        Response response = refresh(original.refreshToken());
        response.expect(200);
        Tokens rotated = tokens(response);
        assertThat(rotated.refreshToken()).isNotEqualTo(original.refreshToken());
        assertThat(jwtDecoder.decode(rotated.accessToken()).getClaimAsString("role")).isEqualTo("ADMIN");
        assertThat(revoked(original.refreshToken())).isTrue();
        assertThat(revoked(rotated.refreshToken())).isFalse();
        refresh(original.refreshToken()).expect(401);
        assertThat(activeRefreshTokenCount(user.getId())).isEqualTo(1);
        request("GET", "/users", rotated.accessToken(), null).expect(200);
    }

    @Test
    void expiredAndUnknownRefreshTokensAreRejected() throws Exception {
        User user = createUser(Role.USER);
        String expiredToken = UUID.randomUUID().toString().replace("-", "") + "E".repeat(11);
        refreshTokenRepository.saveAndFlush(RefreshToken.createRefreshToken(user, hash(expiredToken), -1));
        refresh(expiredToken).expect(401);
        refresh(UUID.randomUUID().toString().replace("-", "") + "U".repeat(11)).expect(401);
        assertThat(jdbc.queryForObject("select count(*) from refresh_token where user_id = ?", Long.class, user.getId())).isEqualTo(1);
    }

    @Test
    void logoutRevokesRefreshTokenAndPreventsItsReuse() throws Exception {
        User user = createUser(Role.USER);
        Tokens tokens = login(user);
        logout(tokens.refreshToken()).expect(204);
        assertThat(revoked(tokens.refreshToken())).isTrue();
        refresh(tokens.refreshToken()).expect(401);
        assertThat(activeRefreshTokenCount(user.getId())).isZero();
    }

    private String signedToken(User user, String tokenIssuer, Instant issuedAt, Instant expiresAt) {
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(tokenIssuer)
                .subject(user.getId().toString())
                .claim("role", user.getRole().name())
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
