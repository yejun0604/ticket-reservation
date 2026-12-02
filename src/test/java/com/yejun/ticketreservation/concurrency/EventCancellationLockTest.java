package com.yejun.ticketreservation.concurrency;

import com.yejun.ticketreservation.domain.EventStatus;
import com.yejun.ticketreservation.domain.ReservationStatus;
import com.yejun.ticketreservation.domain.Role;
import com.yejun.ticketreservation.dto.ReservationDetailResponseDto;
import com.yejun.ticketreservation.exception.EventNotReservableException;
import com.yejun.ticketreservation.exception.ReservationAlreadyCancelledException;
import com.yejun.ticketreservation.service.EventService;
import com.yejun.ticketreservation.support.ConcurrencyTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@ActiveProfiles("test")
class EventCancellationLockTest extends ConcurrencyTestSupport {

    @Autowired EventService eventService;

    @Test
    void cancellationBlocksNewReservation() throws Exception {
        long user = createUser(Role.USER).getId();
        EventFixture event = createEvent(1);

        RaceResult<Void, ReservationDetailResponseDto> race = runOrdered(
                () -> eventRepository.findByIdForCancellation(event.eventId()).orElseThrow(),
                () -> cancelEvent(event),
                () -> reservationService.createReservation(user, reservationRequest(event)));

        assertThat(race.first().failure()).isNull();
        assertThat(race.second().failure()).isInstanceOf(EventNotReservableException.class);
        assertThat(eventRepository.findById(event.eventId()).orElseThrow().getStatus())
                .isEqualTo(EventStatus.CANCELLED);
        assertThat(remaining(event)).isEqualTo(1);
        assertThat(reservationCount(user)).isZero();
    }

    @Test
    void reservationFirstThenCancellationRestoresStock() throws Exception {
        long user = createUser(Role.USER).getId();
        EventFixture event = createEvent(1);

        RaceResult<ReservationDetailResponseDto, Void> race = runOrdered(
                () -> {
                    userRepository.findByIdForActiveOperation(user).orElseThrow();
                    eventRepository.findByIdForReservation(event.eventId()).orElseThrow();
                },
                () -> reservationService.createReservation(user, reservationRequest(event)),
                () -> cancelEvent(event));

        assertThat(race.first().failure()).isNull();
        assertThat(race.second().failure()).isNull();

        assertCancelled(event, race.first().value().getReservationId());
    }

    @Test
    void eventCancellationFirstBlocksIndividualCancellation() throws Exception {
        long user = createUser(Role.USER).getId();
        EventFixture event = createEvent(1);

        long reservation = reservationService
                .createReservation(user, reservationRequest(event))
                .getReservationId();

        RaceResult<Void, Void> race = runOrdered(
                () -> eventRepository.findByIdForCancellation(event.eventId()).orElseThrow(),
                () -> cancelEvent(event),
                () -> cancelReservation(user, reservation));

        assertThat(race.first().failure()).isNull();
        assertThat(race.second().failure())
                .isInstanceOf(ReservationAlreadyCancelledException.class);

        assertCancelled(event, reservation);
    }

    @Test
    void individualCancellationFirstRestoresStockOnlyOnce() throws Exception {
        long user = createUser(Role.USER).getId();
        EventFixture event = createEvent(1);

        long reservation = reservationService
                .createReservation(user, reservationRequest(event))
                .getReservationId();

        RaceResult<Void, Void> race = runOrdered(
                () -> eventRepository.findByIdForReservation(event.eventId()).orElseThrow(),
                () -> cancelReservation(user, reservation),
                () -> cancelEvent(event));

        assertThat(race.first().failure()).isNull();
        assertThat(race.second().failure()).isNull();

        assertCancelled(event, reservation);
    }

    private Void cancelEvent(EventFixture event) {
        eventService.cancelEvent(event.eventId());
        return null;
    }

    private Void cancelReservation(long user, long reservation) {
        reservationService.cancelReservation(user, reservation);
        return null;
    }

    private void assertCancelled(EventFixture event, long reservation) {
        assertThat(eventRepository.findById(event.eventId()).orElseThrow().getStatus())
                .isEqualTo(EventStatus.CANCELLED);

        assertThat(reservationRepository.findById(reservation).orElseThrow().getStatus())
                .isEqualTo(ReservationStatus.CANCELLED);

        assertThat(remaining(event)).isEqualTo(event.totalQuantity());
    }
}