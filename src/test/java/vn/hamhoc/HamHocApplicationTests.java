package vn.hamhoc;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.hamhoc.auth.mail.PasswordResetDelivery;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@RecordApplicationEvents
@EnabledIf(value = "postgresAvailable", disabledReason = "Docker hoặc cơ sở dữ liệu test không khả dụng")
class HamHocApplicationTests {

    private static final String TEST_JDBC_URL = System.getenv("HAMHOC_TEST_JDBC_URL");
    private static PostgreSQLContainer postgres;

    static boolean postgresAvailable() {
        return TEST_JDBC_URL != null || DockerClientFactory.instance().isDockerAvailable();
    }

    @DynamicPropertySource
    static void configureTestEnvironment(DynamicPropertyRegistry registry) {
        if (TEST_JDBC_URL != null) {
            registry.add("spring.datasource.url", () -> TEST_JDBC_URL);
            registry.add("spring.datasource.username", () -> System.getenv("HAMHOC_TEST_DB_USER"));
            registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("HAMHOC_TEST_DB_PASSWORD", ""));
        } else {
            postgres = new PostgreSQLContainer("postgres:16");
            postgres.start();
            registry.add("spring.datasource.url", postgres::getJdbcUrl);
            registry.add("spring.datasource.username", postgres::getUsername);
            registry.add("spring.datasource.password", postgres::getPassword);
        }
        registry.add("hamhoc.jwt.secret", () -> "test-only-signing-key-".repeat(2));
        registry.add("hamhoc.app.min-version", () -> "1.0.0");
    }

    @AfterAll
    static void stopPostgres() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApplicationEvents events;

    private static final String PASSWORD = "mật-khẩu-bắt-đầu";
    private static final String NEW_PASSWORD = "mật-khẩu-mới";

    @Test
    void createsGuestReadsProfileRotatesTokensAndRevokesDeviceSessionOnReuse()
            throws Exception {
        Boolean migrationApplied = jdbc.queryForObject("""
                select success
                from public.flyway_schema_history
                where version = '1'
                """, Boolean.class);
        assertThat(migrationApplied).isTrue();

        byte[] guestBody = mvc.perform(post("/v1/auth/guest")
                        .header("X-Platform", "android")
                        .header("X-App-Version", "1.0.0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.expires_in").value(900))
                .andExpect(jsonPath("$.user.is_guest").value(true))
                .andReturn().getResponse().getContentAsByteArray();

        var guest = jsonMapper.readTree(guestBody);
        String userId = guest.get("user").get("id").stringValue();
        String oldRefreshToken = guest.get("refresh_token").stringValue();

        checkProfile(guest.get("access_token").stringValue(), userId);

        byte[] rotatedBody = refresh(oldRefreshToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expires_in").value(900))
                .andReturn().getResponse().getContentAsByteArray();

        var rotated = jsonMapper.readTree(rotatedBody);
        String newRefreshToken = rotated.get("refresh_token").stringValue();
        assertThat(newRefreshToken).isNotBlank().isNotEqualTo(oldRefreshToken);
        checkProfile(rotated.get("access_token").stringValue(), userId);

        refresh(oldRefreshToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("refresh_invalid"));

        refresh(newRefreshToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("refresh_invalid"));
    }

    @Test
    void emailUpgradePreservesProgressAndEmailConflictDoesNotMergeGuests() throws Exception {
        var owner = createGuest();
        String ownerId = owner.get("user").get("id").stringValue();
        jdbc.update("update user_stats set total_xp = 45 where user_id = ?::uuid", ownerId);
        String email = "owner@example.com";
        upgrade(owner, "OWNER@example.com").andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(ownerId))
                .andExpect(jsonPath("$.is_guest").value(false));

        mvc.perform(get("/v1/me").header("Authorization", bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.is_guest").value(false))
                .andExpect(jsonPath("$.stats.total_xp").value(45));
        assertThat(jdbc.queryForObject("""
                select password_hash from users where id = ?::uuid
                """, String.class, ownerId)).startsWith("$2").isNotEqualTo(PASSWORD);
        assertThat(jdbc.queryForObject("""
                select provider_uid from user_identities where user_id = ?::uuid
                """, String.class, ownerId)).isEqualTo(email);

        var other = createGuest();
        upgrade(other, email).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("identity_in_use"));
        checkProfile(other.get("access_token").stringValue(),
                other.get("user").get("id").stringValue());
    }

    @Test
    void emailLoginReturnsRotatableSessionAndWrongOrUnknownCredentialsMatch() throws Exception {
        var guest = createGuest();
        upgrade(guest, "login@example.com").andExpect(status().isOk());
        var tokens = read(login("LOGIN@example.com", PASSWORD)
                .andExpect(status().isOk()).andExpect(jsonPath("$.expires_in").value(900)));
        refresh(tokens.get("refresh_token").stringValue()).andExpect(status().isOk());
        String wrong = login("login@example.com", "wrong")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("invalid_credentials"))
                .andReturn().getResponse().getContentAsString();
        String missing = login("nobody@example.com", "wrong")
                .andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        assertThat(missing).isEqualTo(wrong);
    }

    @Test
    void passwordResetHidesUnknownEmailExpiresAndConsumesTokenOnlyOnce() throws Exception {
        var guest = createGuest();
        String email = "reset@example.com";
        upgrade(guest, email).andExpect(status().isOk());
        forgot("nobody@example.com").andExpect(status().isAccepted());
        assertThat(events.stream(PasswordResetDelivery.Requested.class)).isEmpty();
        forgot(email).andExpect(status().isAccepted());
        var expired = events.stream(PasswordResetDelivery.Requested.class).findFirst().orElseThrow();
        jdbc.update("""
                update password_resets set expires_at = now() - interval '1 second'
                where user_id = ?::uuid
                """, guest.get("user").get("id").stringValue());
        reset(expired.token()).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("reset_token_invalid"));

        events.clear();
        forgot(email).andExpect(status().isAccepted());
        var request = events.stream(PasswordResetDelivery.Requested.class).findFirst().orElseThrow();
        assertThat(jdbc.queryForObject("""
                select token_hash from password_resets where user_id = ?::uuid and used_at is null
                """, String.class, guest.get("user").get("id").stringValue()))
                .hasSize(64).isNotEqualTo(request.token());
        reset(request.token()).andExpect(status().isNoContent());
        reset(request.token()).andExpect(status().isUnauthorized());
        login(email, PASSWORD).andExpect(status().isUnauthorized());
        login(email, NEW_PASSWORD).andExpect(status().isOk());
        refresh(guest.get("refresh_token").stringValue()).andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRevokesOnlyOwnedDeviceOrAllOwnedDevices() throws Exception {
        var guest = createGuest();
        String email = "logout@example.com";
        upgrade(guest, email).andExpect(status().isOk());
        var first = read(login(email, PASSWORD).andExpect(status().isOk()));
        var second = read(login(email, PASSWORD).andExpect(status().isOk()));
        var stranger = createGuest();

        logout(first, Map.of("refresh_token", stranger.get("refresh_token").stringValue()))
                .andExpect(status().isUnauthorized());
        refresh(stranger.get("refresh_token").stringValue()).andExpect(status().isOk());

        logout(first, Map.of("refresh_token", first.get("refresh_token").stringValue()))
                .andExpect(status().isNoContent());
        refresh(first.get("refresh_token").stringValue()).andExpect(status().isUnauthorized());
        var rotated = read(refresh(second.get("refresh_token").stringValue()).andExpect(status().isOk()));

        logout(rotated, Map.of("all_devices", true)).andExpect(status().isNoContent());
        refresh(rotated.get("refresh_token").stringValue()).andExpect(status().isUnauthorized());
        refresh(guest.get("refresh_token").stringValue()).andExpect(status().isUnauthorized());
    }

    @Test
    void accountDeletionRevokesSessionsAndRetainsAccountData() throws Exception {
        var guest = createGuest();
        String email = "delete@example.com";
        upgrade(guest, email).andExpect(status().isOk());
        String userId = guest.get("user").get("id").stringValue();
        var other = read(login(email, PASSWORD).andExpect(status().isOk()));
        jdbc.update("update user_stats set total_xp = 25 where user_id = ?::uuid", userId);
        mvc.perform(delete("/v1/me").header("Authorization", bearer(guest)))
                .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("""
                select status = 'deleted' and deleted_at is not null
                from users where id = ?::uuid
                """, Boolean.class, userId)).isTrue();
        assertThat(jdbc.queryForObject("""
                select total_xp from user_stats where user_id = ?::uuid
                """, Integer.class, userId)).isEqualTo(25);
        assertThat(jdbc.queryForObject("""
                select count(*) from user_identities where user_id = ?::uuid
                """, Integer.class, userId)).isEqualTo(1);
        login(email, PASSWORD).andExpect(status().isUnauthorized());
        refresh(guest.get("refresh_token").stringValue()).andExpect(status().isUnauthorized());
        refresh(other.get("refresh_token").stringValue()).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/me").header("Authorization", bearer(other)))
                .andExpect(status().isUnauthorized());
    }

    private JsonNode createGuest() throws Exception {
        return read(mvc.perform(post("/v1/auth/guest").header("X-Platform", "android"))
                .andExpect(status().isCreated()));
    }

    private ResultActions upgrade(JsonNode session, String email) throws Exception {
        return mvc.perform(post("/v1/auth/upgrade/email").header("Authorization", bearer(session))
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(Map.of("email", email, "password", PASSWORD))));
    }

    private ResultActions login(String email, String password) throws Exception {
        return mvc.perform(post("/v1/auth/login").header("X-Platform", "ios")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(Map.of("email", email, "password", password))));
    }

    private ResultActions forgot(String email) throws Exception {
        return mvc.perform(post("/v1/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(Map.of("email", email))));
    }

    private ResultActions reset(String token) throws Exception {
        return mvc.perform(post("/v1/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(Map.of("token", token, "password", NEW_PASSWORD))));
    }

    private ResultActions logout(JsonNode session, Map<String, ?> body) throws Exception {
        return mvc.perform(post("/v1/auth/logout").header("Authorization", bearer(session))
                .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsBytes(body)));
    }

    private static String bearer(JsonNode session) {
        return "Bearer " + session.get("access_token").stringValue();
    }

    private JsonNode read(ResultActions result) throws Exception {
        return jsonMapper.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private void checkProfile(String accessToken, String expectedUserId) throws Exception {
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(expectedUserId))
                .andExpect(jsonPath("$.is_guest").value(true))
                .andExpect(jsonPath("$.settings.daily_goal_xp").value(20))
                .andExpect(jsonPath("$.settings.reminder_time").value("20:00"))
                .andExpect(jsonPath("$.stats.total_xp").value(0))
                .andExpect(jsonPath("$.wallet.hearts").value(5));
    }

    private ResultActions refresh(String refreshToken) throws Exception {
        return mvc.perform(post("/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(
                        Map.of("refresh_token", refreshToken))));
    }
}