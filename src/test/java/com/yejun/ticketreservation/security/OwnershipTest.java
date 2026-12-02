package com.yejun.ticketreservation.security;

import com.yejun.ticketreservation.domain.ReservationStatus;
import com.yejun.ticketreservation.domain.Role;
import com.yejun.ticketreservation.domain.User;
import com.yejun.ticketreservation.support.SecurityIntegrationTestSupport;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OwnershipTest extends SecurityIntegrationTestSupport {

    @Test
    void ownerCanBookReadAndCancelReservationButOtherUsersIncludingAdminCannot() throws Exception {
        User owner = createUser(Role.USER);
        User other = createUser(Role.USER);
        User admin = createUser(Role.ADMIN);
        EventFixture event = createEvent(2);
        String ownerToken = login(owner).accessToken();
        String otherToken = login(other).accessToken();
        String adminToken = login(admin).accessToken();
        long reservationId = book(event, ownerToken);
        String path = "/reservations/" + reservationId;
        Response detail = request("GET", path, ownerToken, null);
        detail.expect(200);
        assertThat(detail.json().path("userId").asLong()).isEqualTo(owner.getId());
        assertThat(detail.json().path("status").asText()).isEqualTo("CONFIRMED");
        assertThat(remaining(event)).isEqualTo(1);

        for (String token : List.of(otherToken, adminToken)) {
            request("GET", path, token, null).expect(404);
            request("PATCH", path + "/cancel", token, null).expect(404);
        }
        assertThat(reservationRepository.findById(reservationId).orElseThrow().getStatus()).isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(remaining(event)).isEqualTo(1);

        request("PATCH", path + "/cancel", ownerToken, null).expect(204);
        assertThat(reservationRepository.findById(reservationId).orElseThrow().getStatus()).isEqualTo(ReservationStatus.CANCELLED);
        assertThat(remaining(event)).isEqualTo(2);
    }

    @Test
    void reservationListAndTotalCountAreScopedToAuthenticatedUser() throws Exception {
        User first = createUser(Role.USER);
        User second = createUser(Role.ADMIN);
        User empty = createUser(Role.USER);
        EventFixture event = createEvent(4);
        String firstToken = login(first).accessToken();
        String secondToken = login(second).accessToken();
        String emptyToken = login(empty).accessToken();
        long firstId = book(event, firstToken);
        long secondId = book(event, secondToken);
        long thirdId = book(event, firstToken);
        assertPage(firstToken, 0, 2, thirdId);
        assertPage(firstToken, 1, 2, firstId);
        assertPage(secondToken, 0, 1, secondId);
        assertPage(emptyToken, 0, 0);
    }

    @Test
    void reservationRequestCannotImpersonateAnotherUser() throws Exception {
        User owner = createUser(Role.USER);
        User other = createUser(Role.USER);
        EventFixture event = createEvent(2);
        Map<String, Object> body = new HashMap<>(reservationBody(event));
        body.put("userId", other.getId());
        Response response = request("POST", "/reservations", login(owner).accessToken(), body);
        assertThat(response.status()).isIn(201, 400);
        assertThat(reservationCount(other.getId())).isZero();
        if (response.status() == 201) {
            assertThat(response.json().path("userId").asLong()).isEqualTo(owner.getId());
            assertThat(reservationCount(owner.getId())).isEqualTo(1);
            assertThat(remaining(event)).isEqualTo(1);
        } else {
            assertThat(reservationCount(owner.getId())).isZero();
            assertThat(remaining(event)).isEqualTo(2);
        }
    }

    @Test
    void userCanReadOwnAccountButOnlyAdminCanReadOrDeleteAnotherAccount() throws Exception {
        User owner = createUser(Role.USER);
        User other = createUser(Role.USER);
        User admin = createUser(Role.ADMIN);
        String ownerToken = login(owner).accessToken();
        String adminToken = login(admin).accessToken();
        Response self = request("GET", "/users/" + owner.getId(), ownerToken, null);
        self.expect(200);
        assertThat(self.json().path("id").asLong()).isEqualTo(owner.getId());
        assertThat(self.json().has("passwordHash")).isFalse();
        assertThat(self.json().has("password")).isFalse();

        String otherPath = "/users/" + other.getId();
        request("GET", otherPath, ownerToken, null).expect(403);
        request("DELETE", otherPath, ownerToken, null).expect(403);
        assertThat(userRepository.existsByIdAndActiveTrue(other.getId())).isTrue();
        request("GET", otherPath, adminToken, null).expect(200);
        request("DELETE", otherPath, adminToken, null).expect(204);
        assertThat(userRepository.findById(other.getId()).orElseThrow().isActive()).isFalse();
    }

    private void assertPage(String token, int page, long total, Long... ids) throws Exception {
        Response response = request("GET", "/reservations?page=" + page + "&size=1&sort=id,desc", token, null);
        response.expect(200);
        JsonNode json = response.json();
        assertThat(json.path("totalElements").asLong()).isEqualTo(total);
        List<Long> actual = new ArrayList<>();
        for (JsonNode item : json.path("content")) {
            actual.add(item.path("reservationId").asLong());
        }
        assertThat(actual).containsExactly(ids);
    }
}
