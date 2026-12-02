package com.yejun.ticketreservation.support;

import com.yejun.ticketreservation.domain.Event;
import com.yejun.ticketreservation.domain.Role;
import com.yejun.ticketreservation.domain.Ticket;
import com.yejun.ticketreservation.domain.TicketType;
import com.yejun.ticketreservation.domain.User;
import com.yejun.ticketreservation.dto.ReservationCreateRequestDto;
import com.yejun.ticketreservation.dto.ReservationItemRequestDto;
import com.yejun.ticketreservation.repository.EventRepository;
import com.yejun.ticketreservation.repository.ReservationRepository;
import com.yejun.ticketreservation.repository.TicketRepository;
import com.yejun.ticketreservation.repository.UserRepository;
import com.yejun.ticketreservation.service.AuthService;
import com.yejun.ticketreservation.service.ReservationService;
import com.yejun.ticketreservation.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
public abstract class SecurityIntegrationTestSupport {

    protected static final String PASSWORD = "TestPassword123!";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @LocalServerPort
    private int port;

    @Autowired protected UserRepository userRepository;
    @Autowired protected EventRepository eventRepository;
    @Autowired protected TicketRepository ticketRepository;
    @Autowired protected ReservationRepository reservationRepository;
    @Autowired protected PasswordEncoder passwordEncoder;
    @Autowired protected AuthService authService;
    @Autowired protected UserService userService;
    @Autowired protected ReservationService reservationService;
    @Autowired protected PlatformTransactionManager transactionManager;
    @Autowired protected JdbcTemplate jdbc;

    private final String testId = UUID.randomUUID().toString();
    private int userNumber;

    protected String nextEmail() {
        return "rf-" + testId + "-" + (++userNumber) + "@example.com";
    }

    protected String venue() {
        return "ReserveFlow test " + testId;
    }

    protected String futureStart() {
        return LocalDateTime.now().plusDays(7).withNano(0).toString();
    }

    protected User createUser(Role role) {
        User user = User.createUser("Test User", nextEmail(), passwordEncoder.encode(PASSWORD));
        user.setRole(role);
        return userRepository.saveAndFlush(user);
    }

    protected EventFixture createEvent(int quantity) {
        Event event = eventRepository.saveAndFlush(
                Event.createEvent("Test Event", venue(), LocalDateTime.now().plusDays(7)));
        Ticket ticket = ticketRepository.saveAndFlush(
                Ticket.createTicket(event, TicketType.GENERAL, BigDecimal.valueOf(100), quantity));
        return new EventFixture(event.getId(), ticket.getId(), quantity);
    }

    protected Map<String, Object> eventBody(String title) {
        return Map.of("title", title, "venue", venue(), "startTime", futureStart(),
                "tickets", List.of(Map.of("ticketType", "GENERAL", "price", 100, "totalQuantity", 5)));
    }

    protected Map<String, Object> reservationBody(EventFixture event) {
        return Map.of("eventId", event.eventId(), "items", List.of(Map.of("ticketId", event.ticketId(), "quantity", 1)));
    }

    protected ReservationCreateRequestDto reservationRequest(EventFixture event) {
        ReservationItemRequestDto item = new ReservationItemRequestDto();
        item.setTicketId(event.ticketId());
        item.setQuantity(1);
        ReservationCreateRequestDto request = new ReservationCreateRequestDto();
        request.setEventId(event.eventId());
        request.setItems(List.of(item));
        return request;
    }

    protected Response request(String method, String path, String accessToken, Object body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json");
        if (accessToken != null) {
            builder.header("Authorization", "Bearer " + accessToken);
        }
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        }
        HttpResponse<String> response = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(), response.body());
    }

    protected Response loginRequest(String email, String password) throws Exception {
        return request("POST", "/auth/login", null, Map.of("email", email, "password", password));
    }

    protected Tokens login(User user) throws Exception {
        Response response = loginRequest(user.getEmail(), PASSWORD);
        response.expect(200);
        return tokens(response);
    }

    protected Tokens tokens(Response response) {
        JsonNode body = response.json();
        Tokens tokens = new Tokens(body.path("accessToken").asText(), body.path("refreshToken").asText());
        assertThat(tokens.accessToken()).isNotBlank();
        assertThat(tokens.refreshToken()).hasSize(43);
        return tokens;
    }

    protected Response refresh(String token) throws Exception {
        return request("POST", "/auth/refresh", null, Map.of("refreshToken", token));
    }

    protected Response logout(String token) throws Exception {
        return request("POST", "/auth/logout", null, Map.of("refreshToken", token));
    }

    protected long book(EventFixture event, String accessToken) throws Exception {
        Response response = request("POST", "/reservations", accessToken, reservationBody(event));
        response.expect(201);
        long id = response.json().path("reservationId").asLong();
        assertThat(id).isPositive();
        return id;
    }

    protected int remaining(EventFixture event) {
        return ticketRepository.findById(event.ticketId()).orElseThrow().getRemainingQuantity();
    }

    protected boolean revoked(String rawToken) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select revoked from refresh_token where token_hash = ?", Boolean.class, hash(rawToken)));
    }

    protected long activeRefreshTokenCount(long userId) {
        return jdbc.queryForObject("select count(*) from refresh_token where user_id = ? and revoked = false",
                Long.class, userId);
    }

    protected long reservationCount(long userId) {
        return jdbc.queryForObject("select count(*) from reservation where user_id = ?", Long.class, userId);
    }

    protected static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterEach
    void removeTestData() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            List<Long> userIds = jdbc.queryForList("select id from users where email like ?", Long.class,
                    "rf-" + testId + "-%@example.com");
            for (Long userId : userIds) {
                jdbc.update("delete from reservation_item where reservation_id in (select id from reservation where user_id = ?)", userId);
                jdbc.update("delete from reservation where user_id = ?", userId);
                jdbc.update("delete from refresh_token where user_id = ?", userId);
                jdbc.update("delete from users where id = ?", userId);
            }
            List<Long> eventIds = jdbc.queryForList("select id from event where venue = ?", Long.class, venue());
            for (Long eventId : eventIds) {
                jdbc.update("delete from ticket where event_id = ?", eventId);
                jdbc.update("delete from event where id = ?", eventId);
            }
        });
    }

    public record EventFixture(long eventId, long ticketId, int totalQuantity) {}

    public record Tokens(String accessToken, String refreshToken) {}

    public record Response(int status, String body) {
        public void expect(int expected) {
            assertThat(status).as("HTTP status").isEqualTo(expected);
        }

        public JsonNode json() {
            return JSON.readTree(body);
        }
    }
}
