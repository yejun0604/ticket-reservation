package com.yejun.ticketreservation.concurrency;

import com.yejun.ticketreservation.domain.ReservationStatus;
import com.yejun.ticketreservation.domain.Role;
import com.yejun.ticketreservation.domain.User;
import com.yejun.ticketreservation.dto.LoginResponseDto;
import com.yejun.ticketreservation.dto.ReservationDetailResponseDto;
import com.yejun.ticketreservation.exception.UserHasReservationsException;
import com.yejun.ticketreservation.support.ConcurrencyTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;

import static org.assertj.core.api.Assertions.assertThat;

class AccountConcurrencyTest extends ConcurrencyTestSupport {

    @Test
    void bookingFirstBlocksDeletionAndPreservesConfirmedReservation() throws Exception {
        User user = createUser(Role.USER);
        long userId = user.getId();
        EventFixture event = createEvent(1);
        Tokens tokens = login(user);

        RaceResult<ReservationDetailResponseDto, Void> race = runOrdered(
                () -> userRepository.findByIdForActiveOperation(userId).orElseThrow(),
                () -> reservationService.createReservation(userId, reservationRequest(event)),
                () -> delete(userId));

        assertThat(race.first().failure()).isNull();
        assertThat(race.first().value()).isNotNull();
        assertThat(race.second().failure()).isInstanceOf(UserHasReservationsException.class);
        assertThat(userRepository.existsByIdAndActiveTrue(userId)).isTrue();
        assertThat(reservationCount(userId)).isEqualTo(1);
        assertThat(reservationRepository.findById(race.first().value().getReservationId())
                .orElseThrow().getStatus()).isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(remaining(event)).isZero();
        assertThat(revoked(tokens.refreshToken())).isFalse();
    }

    @Test
    void deletionFirstBlocksBookingAndLeavesInventoryUnchanged() throws Exception {
        User user = createUser(Role.USER);
        long userId = user.getId();
        EventFixture event = createEvent(1);
        Tokens tokens = login(user);

        RaceResult<Void, ReservationDetailResponseDto> race = runOrdered(
                () -> userRepository.findByIdForAccountUpdate(userId).orElseThrow(),
                () -> delete(userId),
                () -> reservationService.createReservation(userId, reservationRequest(event)));

        assertThat(race.first().failure()).isNull();
        assertThat(race.second().failure()).isInstanceOf(AccessDeniedException.class);
        assertThat(userRepository.findById(userId).orElseThrow().isActive()).isFalse();
        assertThat(reservationCount(userId)).isZero();
        assertThat(remaining(event)).isEqualTo(1);
        assertThat(revoked(tokens.refreshToken())).isTrue();
    }

    @Test
    void refreshFirstThenDeletionRevokesBothOriginalAndRotatedTokens() throws Exception {
        User user = createUser(Role.USER);
        long userId = user.getId();
        Tokens tokens = login(user);

        RaceResult<LoginResponseDto, Void> race = runOrdered(
                () -> userRepository.findByIdForActiveOperation(userId).orElseThrow(),
                () -> authService.refresh(tokens.refreshToken()),
                () -> delete(userId));

        assertThat(race.first().failure()).isNull();
        assertThat(race.second().failure()).isNull();
        assertThat(race.first().value()).isNotNull();
        LoginResponseDto rotated = race.first().value();
        assertThat(rotated.getRefreshToken()).isNotEqualTo(tokens.refreshToken());
        assertThat(userRepository.findById(userId).orElseThrow().isActive()).isFalse();
        assertThat(revoked(tokens.refreshToken())).isTrue();
        assertThat(revoked(rotated.getRefreshToken())).isTrue();
        assertThat(activeRefreshTokenCount(userId)).isZero();
        refresh(rotated.getRefreshToken()).expect(401);
        request("GET", "/users/" + userId, rotated.getAccessToken(), null).expect(401);
    }

    @Test
    void deletionFirstPreventsTokenRotation() throws Exception {
        User user = createUser(Role.USER);
        long userId = user.getId();
        Tokens tokens = login(user);

        RaceResult<Void, LoginResponseDto> race = runOrdered(
                () -> userRepository.findByIdForAccountUpdate(userId).orElseThrow(),
                () -> delete(userId),
                () -> authService.refresh(tokens.refreshToken()));

        assertThat(race.first().failure()).isNull();
        assertThat(race.second().failure()).isInstanceOf(BadCredentialsException.class);
        assertThat(userRepository.findById(userId).orElseThrow().isActive()).isFalse();
        assertThat(revoked(tokens.refreshToken())).isTrue();
        assertThat(activeRefreshTokenCount(userId)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from refresh_token where user_id = ?", Long.class, userId))
                .isEqualTo(1);
    }

    private Void delete(long userId) {
        userService.deleteUser(userId, userId, Role.USER.name());
        return null;
    }
}
