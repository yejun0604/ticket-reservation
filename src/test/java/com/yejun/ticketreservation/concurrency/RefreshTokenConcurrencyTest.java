package com.yejun.ticketreservation.concurrency;

import com.yejun.ticketreservation.domain.Role;
import com.yejun.ticketreservation.domain.User;
import com.yejun.ticketreservation.dto.LoginResponseDto;
import com.yejun.ticketreservation.repository.RefreshTokenRepository;
import com.yejun.ticketreservation.support.ConcurrencyTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.BadCredentialsException;

import static org.assertj.core.api.Assertions.assertThat;

class RefreshTokenConcurrencyTest extends ConcurrencyTestSupport {

    @Autowired RefreshTokenRepository refreshTokenRepository;

    @Test
    void concurrentRefreshOfSameTokenAllowsExactlyOneRotation() throws Exception {
        User user = createUser(Role.USER);
        long userId = user.getId();
        Tokens original = login(user);
        String rawToken = original.refreshToken();

        RaceResult<LoginResponseDto, LoginResponseDto> race = runOrdered(
                () -> {
                    userRepository.findByIdForActiveOperation(userId).orElseThrow();
                    refreshTokenRepository.findByTokenHash(hash(rawToken)).orElseThrow();
                },
                () -> authService.refresh(rawToken),
                () -> authService.refresh(rawToken));

        assertThat(race.first().failure()).isNull();
        assertThat(race.first().value()).isNotNull();
        assertThat(race.second().failure()).isInstanceOf(BadCredentialsException.class);
        String rotatedToken = race.first().value().getRefreshToken();
        assertThat(rotatedToken).isNotEqualTo(rawToken);
        assertThat(revoked(rawToken)).isTrue();
        assertThat(revoked(rotatedToken)).isFalse();
        assertThat(activeRefreshTokenCount(userId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from refresh_token where user_id = ?", Long.class, userId))
                .isEqualTo(2);
        request("GET", "/users/" + userId, race.first().value().getAccessToken(), null).expect(200);
    }
}
