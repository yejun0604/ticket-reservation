package com.yejun.ticketreservation.security;

import com.yejun.ticketreservation.domain.ReservationStatus;
import com.yejun.ticketreservation.domain.Role;
import com.yejun.ticketreservation.domain.User;
import com.yejun.ticketreservation.support.SecurityIntegrationTestSupport;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AccountDeactivationTest extends SecurityIntegrationTestSupport {

    @Test
    void confirmedReservationPreventsDeletionEvenForAdmin() throws Exception {
        User user = createUser(Role.USER);
        User admin = createUser(Role.ADMIN);
        EventFixture event = createEvent(2);
        Tokens tokens = login(user);
        String adminToken = login(admin).accessToken();
        long reservationId = book(event, tokens.accessToken());
        String path = "/users/" + user.getId();
        request("DELETE", path, tokens.accessToken(), null).expect(409);
        request("DELETE", path, adminToken, null).expect(409);
        assertThat(userRepository.existsByIdAndActiveTrue(user.getId())).isTrue();
        assertThat(revoked(tokens.refreshToken())).isFalse();
        assertThat(reservationRepository.findById(reservationId).orElseThrow().getStatus()).isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(remaining(event)).isEqualTo(1);
    }

    @Test
    void deactivationPreservesHistoryRevokesAllRefreshTokensAndRejectsExistingCredentials() throws Exception {
        User user = createUser(Role.USER);
        EventFixture event = createEvent(2);
        Tokens first = login(user);
        Tokens second = login(user);
        long reservationId = book(event, first.accessToken());
        request("PATCH", "/reservations/" + reservationId + "/cancel", first.accessToken(), null).expect(204);
        assertThat(activeRefreshTokenCount(user.getId())).isEqualTo(2);

        request("DELETE", "/users/" + user.getId(), first.accessToken(), null).expect(204);
        assertThat(userRepository.findById(user.getId()).orElseThrow().isActive()).isFalse();
        assertThat(reservationCount(user.getId())).isEqualTo(1);
        assertThat(reservationRepository.findById(reservationId).orElseThrow().getStatus()).isEqualTo(ReservationStatus.CANCELLED);
        assertThat(remaining(event)).isEqualTo(2);
        assertThat(revoked(first.refreshToken())).isTrue();
        assertThat(revoked(second.refreshToken())).isTrue();
        assertThat(activeRefreshTokenCount(user.getId())).isZero();

        loginRequest(user.getEmail(), PASSWORD).expect(401);
        request("GET", "/reservations", first.accessToken(), null).expect(401);
        request("POST", "/reservations", second.accessToken(), reservationBody(event)).expect(401);
        refresh(first.refreshToken()).expect(401);
        refresh(second.refreshToken()).expect(401);
        assertThat(activeRefreshTokenCount(user.getId())).isZero();
        assertThat(reservationCount(user.getId())).isEqualTo(1);
    }
}
