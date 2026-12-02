package com.yejun.ticketreservation.security;

import com.yejun.ticketreservation.domain.EventStatus;
import com.yejun.ticketreservation.domain.Role;
import com.yejun.ticketreservation.domain.User;
import com.yejun.ticketreservation.support.SecurityIntegrationTestSupport;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AuthorizationTest extends SecurityIntegrationTestSupport {

    @Test
    void anonymousUsersCanReadEventsButCannotAccessProtectedApis() throws Exception {
        User user = createUser(Role.USER);
        EventFixture event = createEvent(5);
        request("GET", "/events", null, null).expect(200);
        request("GET", "/events/" + event.eventId(), null, null).expect(200);
        request("GET", "/users", null, null).expect(401);
        request("GET", "/users/" + user.getId(), null, null).expect(401);
        request("DELETE", "/users/" + user.getId(), null, null).expect(401);
        request("GET", "/reservations", null, null).expect(401);
        request("GET", "/reservations/1", null, null).expect(401);
        request("POST", "/reservations", null, reservationBody(event)).expect(401);
        request("PATCH", "/reservations/1/cancel", null, null).expect(401);
        request("POST", "/events", null, eventBody("Denied Event")).expect(401);
        request("PUT", "/events/" + event.eventId(), null, updateBody()).expect(401);
        request("PATCH", "/events/" + event.eventId() + "/cancel", null, null).expect(401);
        assertThat(userRepository.existsByIdAndActiveTrue(user.getId())).isTrue();
        assertThat(remaining(event)).isEqualTo(5);
    }

    @Test
    void regularUserCannotManageEventsOrListUsers() throws Exception {
        User user = createUser(Role.USER);
        EventFixture event = createEvent(5);
        String token = login(user).accessToken();
        long eventsBefore = jdbc.queryForObject("select count(*) from event where venue = ?", Long.class, venue());
        request("GET", "/users", token, null).expect(403);
        request("POST", "/events", token, eventBody("Denied Event")).expect(403);
        request("PUT", "/events/" + event.eventId(), token, updateBody()).expect(403);
        request("PATCH", "/events/" + event.eventId() + "/cancel", token, null).expect(403);
        assertThat(jdbc.queryForObject("select count(*) from event where venue = ?", Long.class, venue())).isEqualTo(eventsBefore);
        assertThat(eventRepository.findById(event.eventId()).orElseThrow().getTitle()).isEqualTo("Test Event");
        assertThat(eventRepository.findById(event.eventId()).orElseThrow().getStatus()).isEqualTo(EventStatus.OPEN);
    }

    @Test
    void adminCanCreateUpdateAndCancelEventsAndListUsers() throws Exception {
        User admin = createUser(Role.ADMIN);
        String token = login(admin).accessToken();
        request("GET", "/users", token, null).expect(200);
        Response created = request("POST", "/events", token, eventBody("Admin Event"));
        created.expect(201);
        long eventId = created.json().path("id").asLong();
        assertThat(eventId).isPositive();
        assertThat(created.json().path("tickets").size()).isEqualTo(1);
        assertThat(eventRepository.findById(eventId).orElseThrow().getTitle()).isEqualTo("Admin Event");
        request("PUT", "/events/" + eventId, token, updateBody()).expect(200);
        assertThat(eventRepository.findById(eventId).orElseThrow().getTitle()).isEqualTo("Updated Event");
        request("PATCH", "/events/" + eventId + "/cancel", token, null).expect(204);
        assertThat(eventRepository.findById(eventId).orElseThrow().getStatus()).isEqualTo(EventStatus.CANCELLED);
    }

    @Test
    void signupAlwaysCreatesAnActiveRegularUser() throws Exception {
        String email = nextEmail();
        request("POST", "/users", null, Map.of("name", "New User", "email", email, "password", PASSWORD)).expect(201);
        User user = userRepository.findByEmail(email).orElseThrow();
        assertThat(user.getRole()).isEqualTo(Role.USER);
        assertThat(user.isActive()).isTrue();
        assertThat(passwordEncoder.matches(PASSWORD, user.getPasswordHash())).isTrue();
    }

    @Test
    void signupCannotEscalateRoleOrOverrideAccountState() throws Exception {
        String email = nextEmail();
        Response response = request("POST", "/users", null, Map.of("name", "New User", "email", email,
                "password", PASSWORD, "role", "ADMIN", "active", false));
        assertThat(response.status()).isIn(201, 400);
        if (response.status() == 201) {
            User user = userRepository.findByEmail(email).orElseThrow();
            assertThat(user.getRole()).isEqualTo(Role.USER);
            assertThat(user.isActive()).isTrue();
            request("GET", "/users", login(user).accessToken(), null).expect(403);
        } else {
            assertThat(userRepository.findByEmail(email)).isEmpty();
        }
    }

    private Map<String, Object> updateBody() {
        return Map.of("title", "Updated Event", "venue", venue(), "startTime", futureStart());
    }
}
