package com.yejun.ticketreservation.integration;

import com.yejun.ticketreservation.domain.*;
import com.yejun.ticketreservation.dto.*;
import com.yejun.ticketreservation.exception.*;
import com.yejun.ticketreservation.service.EventService;
import com.yejun.ticketreservation.support.SecurityIntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles("test")
class ReservationBusinessTest extends SecurityIntegrationTestSupport {

    @Autowired EventService eventService;

    @Test
    void insufficientStockDoesNotCreateReservation() {
        long user = createUser(Role.USER).getId();
        EventFixture event = createEvent(1);

        assertThatThrownBy(() ->
                reservationService.createReservation(
                        user, requestFor(event, item(event.ticketId(), 2))))
                .isInstanceOf(InsufficientTicketStockException.class);

        assertUnchanged(user, event);
    }

    @Test
    void invalidQuantityIsRejectedAtApiBoundary() throws Exception {
        long userId;
        User user = createUser(Role.USER);
        userId = user.getId();
        EventFixture event = createEvent(1);
        String token = login(user).accessToken();

        for (int quantity : List.of(0, -1)) {
            request("POST", "/reservations", token,
                    Map.of("eventId", event.eventId(), "items",
                            List.of(Map.of(
                                    "ticketId", event.ticketId(),
                                    "quantity", quantity))))
                    .expect(400);
        }

        request("POST", "/reservations", token,
                Map.of("eventId", event.eventId(), "items",
                        List.of(Map.of("ticketId", event.ticketId()))))
                .expect(400);

        assertUnchanged(userId, event);
    }

    @Test
    void duplicateTicketRollsBackFirstItem() {
        long user = createUser(Role.USER).getId();
        EventFixture event = createEvent(2);

        assertThatThrownBy(() ->
                reservationService.createReservation(user,
                        requestFor(event,
                                item(event.ticketId(), 1),
                                item(event.ticketId(), 1))))
                .isInstanceOf(DuplicateReservationTicketException.class);

        assertUnchanged(user, event);
    }

    @Test
    void foreignTicketCannotBeBooked() {
        long user = createUser(Role.USER).getId();
        EventFixture event = createEvent(1);
        EventFixture other = createEvent(1);

        assertThatThrownBy(() ->
                reservationService.createReservation(user,
                        requestFor(event, item(other.ticketId(), 1))))
                .isInstanceOf(TicketEventMismatchException.class);

        assertUnchanged(user, event);
        assertUnchanged(user, other);
    }

    @Test
    void pastEventCannotBeBooked() {
        long user = createUser(Role.USER).getId();

        Event event = eventRepository.saveAndFlush(
                Event.createEvent(
                        "Past",
                        venue(),
                        LocalDateTime.now().minusDays(1)));

        Ticket ticket = ticketRepository.saveAndFlush(
                Ticket.createTicket(
                        event, TicketType.GENERAL, BigDecimal.TEN, 1));

        EventFixture fixture =
                new EventFixture(event.getId(), ticket.getId(), 1);

        assertThatThrownBy(() ->
                reservationService.createReservation(
                        user, reservationRequest(fixture)))
                .isInstanceOf(EventNotReservableException.class);

        assertUnchanged(user, fixture);
    }

    @Test
    void failedSecondItemRollsBackEntireBooking() {
        long user = createUser(Role.USER).getId();
        EventFixture event = createEvent(2);

        Event entity = eventRepository.findById(event.eventId())
                .orElseThrow();

        Ticket vip = ticketRepository.saveAndFlush(
                Ticket.createTicket(
                        entity, TicketType.VIP, BigDecimal.TEN, 1));

        assertThatThrownBy(() ->
                reservationService.createReservation(user,
                        requestFor(event,
                                item(event.ticketId(), 1),
                                item(vip.getId(), 2))))
                .isInstanceOf(InsufficientTicketStockException.class);

        assertUnchanged(user, event);

        assertThat(ticketRepository.findById(vip.getId())
                .orElseThrow().getRemainingQuantity())
                .isEqualTo(1);
    }

    @Test
    void repeatedCancellationCannotRestoreStockTwice() {
        long user = createUser(Role.USER).getId();
        EventFixture event = createEvent(1);

        long id = reservationService
                .createReservation(user, reservationRequest(event))
                .getReservationId();

        reservationService.cancelReservation(user, id);

        assertThatThrownBy(() ->
                reservationService.cancelReservation(user, id))
                .isInstanceOf(ReservationAlreadyCancelledException.class);

        assertThat(remaining(event)).isEqualTo(1);

        assertThat(reservationRepository.findById(id)
                .orElseThrow().getStatus())
                .isEqualTo(ReservationStatus.CANCELLED);
    }

    @Test
    void eventCancellationRestoresAllConfirmedReservations() {
        long first = createUser(Role.USER).getId();
        long second = createUser(Role.USER).getId();
        EventFixture event = createEvent(3);

        long a = reservationService
                .createReservation(first, reservationRequest(event))
                .getReservationId();

        long b = reservationService
                .createReservation(second,
                        requestFor(event, item(event.ticketId(), 2)))
                .getReservationId();

        assertThat(remaining(event)).isZero();

        eventService.cancelEvent(event.eventId());

        assertThat(remaining(event)).isEqualTo(3);

        assertThat(eventRepository.findById(event.eventId())
                .orElseThrow().getStatus())
                .isEqualTo(EventStatus.CANCELLED);

        assertThat(reservationRepository.findById(a)
                .orElseThrow().getStatus())
                .isEqualTo(ReservationStatus.CANCELLED);

        assertThat(reservationRepository.findById(b)
                .orElseThrow().getStatus())
                .isEqualTo(ReservationStatus.CANCELLED);
    }

    @Test
    void duplicateEmailIsRejected() throws Exception {
        User user = createUser(Role.USER);

        request("POST", "/users", null,
                Map.of(
                        "name", "Duplicate",
                        "email", user.getEmail(),
                        "password", PASSWORD))
                .expect(409);

        assertThat(jdbc.queryForObject(
                "select count(*) from users where email = ?",
                Long.class, user.getEmail()))
                .isEqualTo(1L);
    }

    @Test
    void duplicateTicketTypesRollBackEventCreation() throws Exception {
        User admin = createUser(Role.ADMIN);

        Map<String, Object> ticket = Map.of(
                "ticketType", "GENERAL",
                "price", 100,
                "totalQuantity", 5);

        request("POST", "/events", login(admin).accessToken(),
                Map.of(
                        "title", "Duplicate",
                        "venue", venue(),
                        "startTime", futureStart(),
                        "tickets", List.of(ticket, ticket)))
                .expect(400);

        assertThat(jdbc.queryForObject(
                "select count(*) from event where venue = ?",
                Long.class, venue()))
                .isZero();
    }

    private void assertUnchanged(long user, EventFixture event) {
        assertThat(remaining(event))
                .isEqualTo(event.totalQuantity());

        assertThat(reservationCount(user)).isZero();
    }

    private ReservationCreateRequestDto requestFor(
            EventFixture event, ReservationItemRequestDto... items) {

        ReservationCreateRequestDto request =
                new ReservationCreateRequestDto();

        request.setEventId(event.eventId());
        request.setItems(List.of(items));

        return request;
    }

    private ReservationItemRequestDto item(long ticket, int quantity) {
        ReservationItemRequestDto item =
                new ReservationItemRequestDto();

        item.setTicketId(ticket);
        item.setQuantity(quantity);

        return item;
    }
}