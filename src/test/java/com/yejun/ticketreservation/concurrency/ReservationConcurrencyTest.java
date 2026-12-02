package com.yejun.ticketreservation.concurrency;

import com.yejun.ticketreservation.domain.Role;
import com.yejun.ticketreservation.dto.ReservationCreateRequestDto;
import com.yejun.ticketreservation.support.SecurityIntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

@ActiveProfiles("test")
class ReservationConcurrencyTest extends SecurityIntegrationTestSupport {
    @Test
    void reservationOverSellingTest() throws Exception {
        long userA = createUser(Role.USER).getId();
        long userB = createUser(Role.USER).getId();
        EventFixture event = createEvent(1);
        CountDownLatch latch = new CountDownLatch(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        int successes = 0;
        int conflicts = 0;
        try {
            Future<?> a = executor.submit(() -> reserve(userA, event, latch));
            Future<?> b = executor.submit(() -> reserve(userB, event, latch));
            for (Future<?> future : List.of(a, b)) {
                try {
                    future.get(25, TimeUnit.SECONDS);
                    successes++;
                } catch (ExecutionException e) {
                    assertThat(e.getCause()).isInstanceOf(ObjectOptimisticLockingFailureException.class);
                    conflicts++;
                }
            }
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(25, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(successes).isEqualTo(1);
        assertThat(conflicts).isEqualTo(1);
        assertThat(remaining(event)).isZero();
        assertThat(ticketRepository.findById(event.ticketId()).orElseThrow().getVersion()).isEqualTo(1L);
        assertThat(reservationCount(userA) + reservationCount(userB)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from reservation where event_id = ? and status = 'CONFIRMED'", Long.class, event.eventId())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select count(*) from reservation_item where ticket_id = ?", Long.class, event.ticketId())).isEqualTo(1L);
    }

    private void reserve(long userId, EventFixture event, CountDownLatch latch) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setTimeout(20);
        ReservationCreateRequestDto request = reservationRequest(event);
        tx.executeWithoutResult(status -> {
            ticketRepository.findById(event.ticketId()).orElseThrow();
            latch.countDown();
            try {
                if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Both requests did not reach the barrier");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            reservationService.createReservation(userId, request);
        });
    }
}