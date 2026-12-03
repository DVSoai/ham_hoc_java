package vn.hamhoc;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import vn.hamhoc.auth.google.GoogleTokenFixture;
import vn.hamhoc.auth.mail.EmailCodeDelivery;
import vn.hamhoc.auth.service.AccountStatusService;
import vn.hamhoc.auth.service.impl.GoogleAuthService;
import vn.hamhoc.user.service.AccountCleanup;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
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
    private static GoogleTokenFixture google;

    static boolean postgresAvailable() {
        return TEST_JDBC_URL != null || DockerClientFactory.instance().isDockerAvailable();
    }

    @DynamicPropertySource
    static void configureTestEnvironment(DynamicPropertyRegistry registry) throws Exception {
        google = new GoogleTokenFixture();
        registry.add("hamhoc.google.jwks-uri", () -> google.uri().toString());
        registry.add("hamhoc.google.client-ids", () -> GoogleTokenFixture.AUDIENCE);
        if (TEST_JDBC_URL != null) {
            registry.add("spring.datasource.url", () -> TEST_JDBC_URL);
            registry.add("spring.datasource.username", () -> System.getenv("HAMHOC_TEST_DB_USER"));
            registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("HAMHOC_TEST_DB_PASSWORD", ""));
        } else {
            String image = System.getenv().getOrDefault("HAMHOC_TEST_POSTGRES_IMAGE", "postgres:16");
            postgres = new PostgreSQLContainer(
                    DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))
                    .withDatabaseName("postgres");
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
        if (google != null) {
            google.close();
        }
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

    @Autowired
    private AccountCleanup cleanup;

    @Autowired
    private AccountStatusService accountStatus;

    private static final String PASSWORD = "mật-khẩu-bắt-đầu";
    private static final String NEW_PASSWORD = "mật-khẩu-mới";

    @Test
    void createsGuestReadsProfileRotatesTokensAndRevokesDeviceSessionOnReuse()
            throws Exception {
        Boolean migrationApplied = jdbc.queryForObject("""
                select success
                from public.flyway_schema_history
                where version = '2'
                """, Boolean.class);
        assertThat(migrationApplied).isTrue();
        assertThat(jdbc.queryForObject(
                "select to_regclass('public.password_resets') is null", Boolean.class)).isTrue();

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
    void onlyVerifiedEmailsAreUniqueAndUpgradePreservesProgress() throws Exception {
        var owner = createGuest();
        var other = createGuest();
        String ownerId = userId(owner);
        String otherId = userId(other);
        jdbc.update("update user_stats set total_xp = 45 where user_id = ?::uuid", ownerId);
        String email = "owner@example.com";
        var ownerCode = startUpgrade(owner, "OWNER@example.com");
        checkProfileForGuestWithProgress(owner, 45);
        login(email, PASSWORD).andExpect(status().isUnauthorized());
        events.clear();
        forgot(email).andExpect(status().isAccepted());
        assertThat(events.stream(EmailCodeDelivery.Requested.class)).isEmpty();

        ageLastSend(ownerId);
        var otherCode = startUpgrade(other, email);
        assertThat(jdbc.queryForObject("""
                select count(*) from users where (id = ?::uuid or id = ?::uuid)
                    and email is null and password_hash is null and email_verified_at is null
                """, Integer.class, ownerId, otherId)).isEqualTo(2);
        verifyUpgrade(owner, ownerCode.equals("000000") ? "999999" : "000000")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error.code").value("code_invalid"));
        verifyUpgrade(owner, ownerCode)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(ownerId))
                .andExpect(jsonPath("$.is_guest").value(false));
        assertThat(jdbc.queryForObject("""
                select email_verified_at is not null and password_hash like '$2%'
                from users where id = ?::uuid
                """, Boolean.class, ownerId)).isTrue();
        assertThat(jdbc.queryForObject("""
                select provider_uid from user_identities where user_id = ?::uuid
                """, String.class, ownerId)).isEqualTo(email);
        verifyUpgrade(owner, ownerCode).andExpect(status().isConflict());
        verifyUpgrade(other, otherCode).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("identity_in_use"));
        verifyUpgrade(other, otherCode).andExpect(status().isUnprocessableContent());
        upgrade(createGuest(), email).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("identity_in_use"));
        checkProfileForGuestWithProgress(other, 0);
        assertThat(jdbc.queryForObject("""
                select count(*) from user_identities where user_id = ?::uuid
                """, Integer.class, otherId)).isZero();
        mvc.perform(get("/v1/me").header("Authorization", bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stats.total_xp").value(45));
    }

    @Test
    void expiredAndExhaustedVerificationCodesCannotUpgrade() throws Exception {
        var guest = createGuest();
        String id = userId(guest);
        String code = startUpgrade(guest, "verify-attempts@example.com");
        assertThat(jdbc.queryForObject("""
                select code_hash from email_codes where user_id = ?::uuid
                """, String.class, id)).hasSize(64).isNotEqualTo(code);

        String wrongCode = code.equals("000000") ? "999999" : "000000";
        for (int attempt = 0; attempt < 5; attempt++) {
            verifyUpgrade(guest, wrongCode).andExpect(status().isUnprocessableContent())
                    .andExpect(jsonPath("$.error.code").value("code_invalid"));
        }
        assertThat(jdbc.queryForObject("""
                select attempts = 5 and used_at is not null from email_codes where user_id = ?::uuid
                """, Boolean.class, id)).isTrue();
        verifyUpgrade(guest, code).andExpect(status().isUnprocessableContent());

        ageLastSend(id);
        events.clear();
        resend(guest).andExpect(status().isAccepted());
        String replacement = sentCode("verify_email");
        jdbc.update("update email_codes set expires_at = now() - interval '1 second' where user_id = ?::uuid",
                id);
        verifyUpgrade(guest, replacement).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error.code").value("code_expired"));
        checkProfileForGuestWithProgress(guest, 0);
    }

    @Test
    void resendLimitsApplyAcrossAccountsAndAcrossEmailChanges() throws Exception {
        var guest = createGuest();
        var other = createGuest();
        String email = "resend@example.com";
        startUpgrade(guest, email);
        resend(guest).andExpect(status().isTooManyRequests());
        upgrade(other, email).andExpect(status().isTooManyRequests());

        for (int send = 2; send <= 5; send++) {
            ageLastSend(userId(guest));
            resend(guest).andExpect(status().isAccepted());
        }
        ageLastSend(userId(guest));
        resend(guest).andExpect(status().isTooManyRequests());
        upgrade(guest, "resend-other@example.com").andExpect(status().isTooManyRequests());
        upgrade(other, email).andExpect(status().isTooManyRequests());
    }

    @Test
    void emailLoginReturnsRotatableSessionAndWrongOrUnknownCredentialsMatch() throws Exception {
        var guest = createGuest();
        register(guest, "login@example.com");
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
    void passwordResetHidesUnknownEmailExpiresAndConsumesCodeOnlyOnce() throws Exception {
        var guest = createGuest();
        String email = "reset@example.com";
        register(guest, email);
        ageLastSend(userId(guest));
        events.clear();
        forgot("nobody@example.com").andExpect(status().isAccepted());
        assertThat(events.stream(EmailCodeDelivery.Requested.class)).isEmpty();
        forgot(email).andExpect(status().isAccepted());
        String expired = sentCode("reset_password");
        jdbc.update("""
                update email_codes set expires_at = now() - interval '1 second',
                    created_at = now() - interval '61 seconds'
                where user_id = ?::uuid and purpose = 'reset_password'
                """, userId(guest));
        reset(email, expired).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error.code").value("code_expired"));

        events.clear();
        forgot(email).andExpect(status().isAccepted());
        String code = sentCode("reset_password");
        assertThat(jdbc.queryForObject("""
                select code_hash from email_codes where user_id = ?::uuid and purpose = 'reset_password' and used_at is null
                """, String.class, userId(guest))).hasSize(64).isNotEqualTo(code);
        reset(email, code).andExpect(status().isNoContent());
        reset(email, code).andExpect(status().isUnprocessableContent());
        login(email, PASSWORD).andExpect(status().isUnauthorized());
        login(email, NEW_PASSWORD).andExpect(status().isOk());
        refresh(guest.get("refresh_token").stringValue()).andExpect(status().isUnauthorized());
    }

    @Test
    void loginThrottlesOnEmailAcrossIpsAndOnPeerIpAcrossEmails() throws Exception {
        String email = "rate@example.com";
        var guest = createGuest();
        register(guest, email);
        for (int index = 1; index <= 10; index++) {
            loginFrom(email, "wrong", "192.0.2." + index)
                    .andExpect(index == 10 ? status().isTooManyRequests() : status().isUnauthorized());
        }
        loginFrom(email, PASSWORD, "192.0.2.201").andExpect(status().isTooManyRequests());
        for (int index = 1; index <= 10; index++) {
            loginFrom("unknown" + index + "@example.com", "wrong", "198.51.100.20")
                    .andExpect(index == 10 ? status().isTooManyRequests() : status().isUnauthorized());
        }
        loginFrom("another@example.com", "wrong", "198.51.100.20")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("too_many_requests"));
    }

    @Test
    void logoutRevokesOnlyOwnedDeviceOrAllOwnedDevices() throws Exception {
        var guest = createGuest();
        String email = "logout@example.com";
        register(guest, email);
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
        register(guest, email);
        String userId = guest.get("user").get("id").stringValue();
        var other = read(login(email, PASSWORD).andExpect(status().isOk()));
        jdbc.update("update user_stats set total_xp = 25 where user_id = ?::uuid", userId);
        mvc.perform(delete("/v1/me").header("Authorization", bearer(guest)))
                .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("""
                select status = 'deleted' and deleted_at is not null
                    and email is null and password_hash is null and email_verified_at is null
                from users where id = ?::uuid
                """, Boolean.class, userId)).isTrue();
        assertThat(jdbc.queryForObject("""
                select total_xp from user_stats where user_id = ?::uuid
                """, Integer.class, userId)).isEqualTo(25);
        assertThat(jdbc.queryForObject("""
                select count(*) from user_identities where user_id = ?::uuid
                """, Integer.class, userId)).isZero();
        login(email, PASSWORD).andExpect(status().isUnauthorized());
        refresh(guest.get("refresh_token").stringValue()).andExpect(status().isUnauthorized());
        refresh(other.get("refresh_token").stringValue()).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/me").header("Authorization", bearer(other)))
                .andExpect(status().isUnauthorized());
        var replacement = createGuest();
        register(replacement, email);
        assertThat(userId(replacement)).isNotEqualTo(userId);
        login(email, PASSWORD).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("""
                select count(*) from email_codes where user_id = ?::uuid
                """, Integer.class, userId)).isZero();
        cleanup.purge();
        assertThat(jdbc.queryForObject("select count(*) from users where id = ?::uuid", Integer.class, userId))
                .isEqualTo(1);
        jdbc.update("update users set deleted_at = now() - interval '31 days' where id = ?::uuid", userId);
        jdbc.update("""
                update email_codes set used_at = now() - interval '2 days'
                where user_id = ?::uuid
                """, userId(replacement));
        cleanup.purge();
        assertThat(jdbc.queryForObject("select count(*) from users where id = ?::uuid", Integer.class, userId))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from user_stats where user_id = ?::uuid", Integer.class, userId))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from email_codes where user_id = ?::uuid", Integer.class,
                userId(replacement))).isZero();
    }

    @Test
    void lockedAccountRejectsLoginAndRefreshUntilItsLockExpires() throws Exception {
        var guest = createGuest();
        String email = "locked@example.com";
        register(guest, email);
        var id = UUID.fromString(userId(guest));
        accountStatus.lock(id, "Kiểm tra bảo mật", Instant.now().plusSeconds(3600));
        login(email, PASSWORD).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("account_locked"));
        refresh(guest.get("refresh_token").stringValue()).andExpect(status().isUnauthorized());
        jdbc.update("update users set locked_until = now() - interval '1 second' where id = ?", id);
        var unlocked = read(login(email, PASSWORD).andExpect(status().isOk()));
        assertThat(jdbc.queryForObject("""
                select status = 'active' and status_reason is null and status_changed_at = updated_at
                from users where id = ?
                """, Boolean.class, id)).isTrue();
        accountStatus.lock(id, "Kiểm tra lần hai", null);
        mvc.perform(get("/v1/me").header("Authorization", bearer(unlocked)))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete("/v1/me").header("Authorization", bearer(unlocked)))
                .andExpect(status().isNoContent());
    }

    @Test
    void databaseRejectsGuestWithEmailEvenWhenMarkedVerified() throws Exception {
        var guest = createGuest();
        assertThatThrownBy(() -> jdbc.update("""
                update users set email = 'not-a-member@example.com', email_verified_at = now()
                where id = ?::uuid
                """, userId(guest))).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("users_guest_has_no_login");
    }

    @Test
    void googleUpgradeKeepsIdentityProgressAndExistingAccessToken() throws Exception {
        var guest = createGuest();
        String id = userId(guest);
        jdbc.update("update user_stats set total_xp = 66 where user_id = ?::uuid", id);
        upgradeGoogle(guest, googleToken("upgrade-google", "UPGRADE-GOOGLE@example.com"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.is_guest").value(false));
        assertThat(googleOwner("upgrade-google")).isEqualTo(id);
        assertThat(jdbc.queryForMap("""
                select email, display_name, email_verified_at is not null as verified
                from users where id = ?::uuid
                """, id)).containsEntry("email", "upgrade-google@example.com")
                .containsEntry("display_name", "Bạn học Google").containsEntry("verified", true);
        assertThat(events.stream(GoogleAuthService.GoogleGuestUpgraded.class))
                .anyMatch(event -> event.userId().toString().equals(id));
        mvc.perform(get("/v1/me").header("Authorization", bearer(guest)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.is_guest").value(false))
                .andExpect(jsonPath("$.stats.total_xp").value(66));
    }

    @Test
    void existingGoogleIdentitySignsIntoItsOwnerAndCannotMergeAnotherGuest() throws Exception {
        var owner = createGuest();
        var guest = createGuest();
        jdbc.update("update user_stats set total_xp = 17 where user_id = ?::uuid", userId(guest));
        String token = googleToken("owned-google", "owned-google@example.com");
        upgradeGoogle(owner, token).andExpect(status().isOk());
        upgradeGoogle(guest, token).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("identity_in_use"))
                .andExpect(jsonPath("$.error.message").value("Tài khoản Google đã được dùng"));
        var session = read(loginGoogle(token, "192.0.2.10").andExpect(status().isOk())
                .andExpect(jsonPath("$.expires_in").value(900)));
        mvc.perform(get("/v1/me").header("Authorization", bearer(session)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(userId(owner)))
                .andExpect(jsonPath("$.stats.total_xp").value(0));
        refresh(session.get("refresh_token").stringValue()).andExpect(status().isOk());
        checkProfileForGuestWithProgress(guest, 17);
    }

    @Test
    void googleUpgradeRejectsAnEmailAlreadyVerifiedOnAnotherAccount() throws Exception {
        register(createGuest(), "already-verified-google@example.com");
        var guest = createGuest();
        upgradeGoogle(guest, googleToken("already-verified-google", "ALREADY-VERIFIED-GOOGLE@example.com"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("identity_in_use"));
        assertThat(googleOwner("already-verified-google")).isNull();
        checkProfileForGuestWithProgress(guest, 0);
    }

    @Test
    void googleLoginLinksAnExistingVerifiedGmailAddress() throws Exception {
        var owner = createGuest();
        register(owner, "link-google@gmail.com");
        String token = googleToken("link-google", "LINK-GOOGLE@gmail.com");
        var session = read(loginGoogle(token, "192.0.2.11").andExpect(status().isOk()));
        assertThat(googleOwner("link-google")).isEqualTo(userId(owner));
        mvc.perform(get("/v1/me").header("Authorization", bearer(session)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(userId(owner)));
    }

    @Test
    void googleLoginRejectsAutomaticLinkForExternalEmailWithoutHostedDomain() throws Exception {
        String email = "external-google@congty.vn";
        register(createGuest(), email);
        loginGoogle(googleToken("external-google", email), "192.0.2.16")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("identity_in_use"))
                .andExpect(jsonPath("$.error.message")
                        .value("Vui lòng đăng nhập bằng email rồi liên kết Google trong Cài đặt"));
        assertThat(googleOwner("external-google")).isNull();
    }

    @Test
    void googleLoginLinksAnExistingVerifiedWorkspaceEmail() throws Exception {
        var owner = createGuest();
        String email = "workspace-google@congty.vn";
        register(owner, email);
        String token = google.token("workspace-google", email, claims -> claims.claim("hd", "congty.vn"));
        var session = read(loginGoogle(token, "192.0.2.17").andExpect(status().isOk()));
        assertThat(googleOwner("workspace-google")).isEqualTo(userId(owner));
        mvc.perform(get("/v1/me").header("Authorization", bearer(session)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(userId(owner)));
    }

    @Test
    void googleLoginLinksAnExistingVerifiedGooglemailAddress() throws Exception {
        var owner = createGuest();
        String email = "legacy-google@googlemail.com";
        register(owner, email);
        loginGoogle(googleToken("legacy-google", email), "192.0.2.18").andExpect(status().isOk());
        assertThat(googleOwner("legacy-google")).isEqualTo(userId(owner));
    }

    @Test
    void googleRejectsBadTokensAndThrottlesOnlyTheCallingIp() throws Exception {
        String ip = "192.0.2.12";
        loginGoogle(google.token("bad", "bad@example.com", claims -> {}, true), ip)
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.code").value("unauthorized"));
        loginGoogle(google.token("bad", "bad@example.com", claims ->
                        claims.expirationTime(java.util.Date.from(Instant.now().minusSeconds(2)))), ip)
                .andExpect(status().isUnauthorized());
        loginGoogle(google.token("bad", "bad@example.com", claims -> claims.audience("wrong")), ip)
                .andExpect(status().isUnauthorized());
        for (int count = 3; count < 9; count++) {
            loginGoogle("invalid", ip).andExpect(status().isUnauthorized());
        }
        loginGoogle("invalid", ip).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("too_many_requests"));
        String missing = googleToken("not-registered", "not-registered@example.com");
        loginGoogle(missing, ip).andExpect(status().isTooManyRequests());
        loginGoogle(missing, "192.0.2.13").andExpect(status().isNotFound());
    }

    @Test
    void googleLoginUnlocksExpiredAccountLocks() throws Exception {
        var guest = createGuest();
        UUID id = UUID.fromString(userId(guest));
        String token = googleToken("locked-google", "locked-google@example.com");
        upgradeGoogle(guest, token).andExpect(status().isOk());
        accountStatus.lock(id, "test", Instant.now().plusSeconds(60));
        loginGoogle(token, "192.0.2.14").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("account_locked"));
        jdbc.update("update users set locked_until = now() - interval '1 minute' where id = ?", id);
        loginGoogle(token, "192.0.2.14").andExpect(status().isOk());
    }

    @Test
    void googleLoginDoesNotIssueTokensToDeletedOrUnlinkedAccounts() throws Exception {
        var guest = createGuest();
        String token = googleToken("deleted-google", "deleted-google@example.com");
        upgradeGoogle(guest, token).andExpect(status().isOk());
        mvc.perform(delete("/v1/me").header("Authorization", bearer(guest))).andExpect(status().isNoContent());
        // A normal deletion removes the identity. An identity still pointing at a deleted user must also be rejected.
        loginGoogle(token, "192.0.2.15").andExpect(status().isNotFound());
        jdbc.update("""
                insert into user_identities (id, user_id, provider, provider_uid, created_at)
                values (?, ?::uuid, 'google', 'deleted-google', now())
                """, UUID.randomUUID(), userId(guest));
        loginGoogle(token, "192.0.2.15").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("unauthorized"));
    }

    private String googleToken(String subject, String email) throws Exception {
        return google.token(subject, email, claims -> {});
    }

    private String googleOwner(String subject) {
        return jdbc.queryForObject("""
                select (select user_id::text from user_identities where provider = 'google' and provider_uid = ?)
                """, String.class, subject);
    }

    private ResultActions upgradeGoogle(JsonNode guest, String token) throws Exception {
        return mvc.perform(post("/v1/auth/upgrade/google").header("Authorization", bearer(guest))
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(Map.of("id_token", token))));
    }

    private ResultActions loginGoogle(String token, String ip) throws Exception {
        return mvc.perform(post("/v1/auth/login/google").header("X-Platform", "android")
                .with(request -> { request.setRemoteAddr(ip); return request; })
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(Map.of("id_token", token))));
    }

    @Test
    void guestCreationAndRotationBothIssueA180DayRefreshToken() throws Exception {
        var guest = createGuest();
        String token = guest.get("refresh_token").stringValue();
        assertRefreshTtl(token, 180);
        var rotated = read(refresh(token).andExpect(status().isOk()));
        assertRefreshTtl(rotated.get("refresh_token").stringValue(), 180);
    }

    @Test
    void emailUpgradeKeepsTheCurrentExpiryAndNextRotationUses60Days() throws Exception {
        var guest = createGuest();
        String token = guest.get("refresh_token").stringValue();
        assertRefreshTtl(token, 180);
        register(guest, "refresh-ttl-email@example.com");
        assertRefreshTtl(token, 180);
        var rotated = read(refresh(token).andExpect(status().isOk()));
        assertRefreshTtl(rotated.get("refresh_token").stringValue(), 60);
    }

    @Test
    void googleUpgradeKeepsTheCurrentExpiryAndNextRotationUses60Days() throws Exception {
        var guest = createGuest();
        String token = guest.get("refresh_token").stringValue();
        assertRefreshTtl(token, 180);
        upgradeGoogle(guest, googleToken("refresh-ttl-google", "refresh-ttl-google@example.com"))
                .andExpect(status().isOk());
        assertRefreshTtl(token, 180);
        var rotated = read(refresh(token).andExpect(status().isOk()));
        assertRefreshTtl(rotated.get("refresh_token").stringValue(), 60);
    }

    private void assertRefreshTtl(String token, long days) throws Exception {
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        String hash = java.util.HexFormat.of().formatHex(
                digest.digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        long seconds = jdbc.queryForObject("""
                select extract(epoch from (expires_at - created_at))::bigint
                from refresh_tokens where token_hash = ?
                """, Long.class, hash);
        assertThat(seconds).isEqualTo(java.time.Duration.ofDays(days).toSeconds());
    }

    @Test
    void contentImportsCanonicalPackAndReimportKeepsIdsAndVersions() throws Exception {
        resetContent();
        String auth = contentAdmin();
        var pack = contentPack();
        var first = read(importContent(auth, pack).andExpect(status().isOk())
                .andExpect(jsonPath("$.new_lessons").value(6))
                .andExpect(jsonPath("$.new_senses").value(19))
                .andExpect(jsonPath("$.new_symbols").value(11))
                .andExpect(jsonPath("$.draft_version").value(1)));
        assertThat(contentCounts()).containsExactly(3, 6, 69, 19, 11, 0, 1);
        var unitIds = jdbc.queryForList("select id from units order by code");
        var lessonIds = jdbc.queryForList("select id, code, version from lessons order by code");
        var exerciseIds = jdbc.queryForList("select id from exercises order by id");
        var senses = jdbc.queryForList("select id from senses order by code");
        var symbols = jdbc.queryForList("select id from symbols order by code");
        assertThat(jdbc.queryForObject("select count(*) from lessons where status = 'active' and published_version is null", Integer.class)).isEqualTo(6);
        assertThat(jdbc.queryForObject("select count(*) from lesson_new_items", Integer.class)).isPositive();
        assertThat(jdbc.queryForObject("select count(*) from exercise_targets", Integer.class)).isPositive();

        importContent(auth, pack).andExpect(status().isOk())
                .andExpect(jsonPath("$.new_lessons").value(0))
                .andExpect(jsonPath("$.updated_lessons").value(0))
                .andExpect(jsonPath("$.updated_senses").value(0))
                .andExpect(jsonPath("$.updated_symbols").value(0))
                .andExpect(jsonPath("$.draft_id").value(first.get("draft_id").stringValue()));
        assertThat(contentCounts()).containsExactly(3, 6, 69, 19, 11, 0, 1);
        assertThat(jdbc.queryForList("select id from units order by code")).isEqualTo(unitIds);
        assertThat(jdbc.queryForList("select id, code, version from lessons order by code")).isEqualTo(lessonIds);
        assertThat(jdbc.queryForList("select id from exercises order by id")).isEqualTo(exerciseIds);
        assertThat(jdbc.queryForList("select id from senses order by code")).isEqualTo(senses);
        assertThat(jdbc.queryForList("select id from symbols order by code")).isEqualTo(symbols);
    }

    @Test
    void contentUpdatesOnlyTheChangedLessonAndKeepsItsId() throws Exception {
        resetContent();
        String auth = contentAdmin();
        var pack = contentPack();
        importContent(auth, pack).andExpect(status().isOk());
        String code = "vi-ko.l0.u1.l01";
        var original = jdbc.queryForMap("select id, version from lessons where code = ?", code);
        var untouched = jdbc.queryForList("select id, version from lessons where code <> ? order by code", code);
        var exercises = jdbc.queryForList("""
                select e.id from exercises e join lessons l on l.id = e.lesson_id
                where l.code <> ? order by e.id
                """, code);
        editContent(pack, "l0_u1/lesson_01.json", tree -> tree.put("estimated_minutes", 6));
        importContent(auth, pack).andExpect(status().isOk())
                .andExpect(jsonPath("$.new_lessons").value(0))
                .andExpect(jsonPath("$.updated_lessons").value(1));
        assertThat(jdbc.queryForMap("select id, version from lessons where code = ?", code))
                .containsEntry("id", original.get("id")).containsEntry("version", 2);
        assertThat(jdbc.queryForList("select id, version from lessons where code <> ? order by code", code))
                .isEqualTo(untouched);
        assertThat(jdbc.queryForList("""
                select e.id from exercises e join lessons l on l.id = e.lesson_id
                where l.code <> ? order by e.id
                """, code)).isEqualTo(exercises);
        assertThat(jdbc.queryForObject("""
                select rl.lesson_version from release_lessons rl join lessons l on l.id = rl.lesson_id
                where l.code = ?
                """, Integer.class, code)).isEqualTo(2);
        int revisedExercises = jdbc.queryForObject("""
                select count(*) from exercises e join lessons l on l.id = e.lesson_id
                where l.code = ? and e.lesson_version = 2
                """, Integer.class, code);
        assertThat(revisedExercises).isPositive();
        assertThat(contentCounts()).containsExactly(3, 6, 69 + revisedExercises, 19, 11, 0, 1);
    }

    @Test
    void contentRejectsSchemaAnswerAndReferenceErrorsWithoutWriting() throws Exception {
        resetContent();
        String auth = contentAdmin();
        var pack = contentPack();
        editContent(pack, "l0_u1/lesson_01.json", tree -> tree.put("estimated_minutes", 100));
        importContent(auth, pack).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error.code").value("validation_failed"))
                .andExpect(jsonPath("$.error.details[0].file").isString());
        assertThat(contentCounts()).containsOnly(0);
        pack = contentPack();
        editContent(pack, "l0_u1/lesson_01.json", tree -> {
            ((ObjectNode) tree.path("exercises").get(2)).put("answer", "unknown");
            ((ObjectNode) tree.path("exercises").get(0)).put("symbol", "ko-sym-missing");
        });
        editContent(pack, "l0_u1/lesson_07.json", tree -> {
            for (var exercise : tree.path("exercises")) {
                if (exercise.path("type").asString().equals("word_intro")) {
                    ((ObjectNode) exercise).put("sense", "ko-missing-1");
                    break;
                }
            }
        });
        var failure = read(importContent(auth, pack).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error.code").value("validation_failed")));
        assertThat(failure.toString()).contains("ko-sym-missing", "ko-missing-1", "không nằm trong options", "e01", "e03");
        assertThat(contentCounts()).containsOnly(0);
    }

    @Test
    void contentRequiresMediaCreditAndUpsertsCreditedPayloadAudio() throws Exception {
        resetContent();
        String auth = contentAdmin();
        var pack = contentPack();
        String key = "ko/audio/l0/example.mp3";
        editContent(pack, "l0_u1/lesson_01.json", tree -> {
            var exercise = (ObjectNode) tree.path("exercises").get(2);
            ((ObjectNode) exercise.path("audio")).put("key", key);
        });
        var failed = read(importContent(auth, pack).andExpect(status().isUnprocessableContent()));
        assertThat(failed.toString()).contains(key);
        assertThat(contentCounts()).containsOnly(0);
        editContent(pack, "l0_u1/lesson_01.json", tree -> {
            var audio = (ObjectNode) tree.path("exercises").get(2).path("audio");
            audio.putObject("credit").put("source", "recorded").put("license", "CC0");
        });
        importContent(auth, pack).andExpect(status().isOk());
        importContent(auth, pack).andExpect(status().isOk()).andExpect(jsonPath("$.updated_lessons").value(0));
        assertThat(jdbc.queryForMap("select kind, source, license from media_assets where key = ?", key))
                .containsEntry("kind", "audio").containsEntry("source", "recorded").containsEntry("license", "CC0");
        assertThat(contentCounts()).containsExactly(3, 6, 69, 19, 11, 1, 1);
    }

    @Test
    void contentEnforcesTheSeededExerciseCatalogAndStoresOnlyPayloadFields() throws Exception {
        resetContent();
        String auth = contentAdmin();
        var pack = contentPack();
        String original = jdbc.queryForObject(
                "select payload_schema::text from exercise_types where code = 'symbol_intro'", String.class);
        jdbc.update("update exercise_types set payload_schema = '{\"required\":[\"unknown\"]}'::jsonb where code = 'symbol_intro'");
        try {
            var failure = read(importContent(auth, pack).andExpect(status().isUnprocessableContent()));
            assertThat(failure.toString()).contains("unknown", "e01");
            assertThat(contentCounts()).containsOnly(0);
        } finally {
            jdbc.update("update exercise_types set payload_schema = cast(? as jsonb) where code = 'symbol_intro'", original);
        }
        importContent(auth, pack).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("""
                select count(*) from exercises where jsonb_exists(payload, 'id') or jsonb_exists(payload, 'type')
                """,
                Integer.class)).isZero();
    }

    @Test
    void contentPublishesDraftAndRejectsRepeatPublish() throws Exception {
        resetContent();
        String auth = contentAdmin();
        var imported = read(importContent(auth, contentPack()).andExpect(status().isOk()));
        String draft = imported.get("draft_id").stringValue();
        mvc.perform(get("/v1/admin/content/releases").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("draft"))
                .andExpect(jsonPath("$[0].lesson_count").value(6));
        mvc.perform(contentRelease(draft, "publish").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("published"))
                .andExpect(jsonPath("$.published_by").isString()).andExpect(jsonPath("$.published_at").isNotEmpty());
        assertThat(jdbc.queryForObject("select count(*) from lessons where published_version is not null", Integer.class))
                .isEqualTo(6);
        mvc.perform(contentRelease(draft, "publish").header("Authorization", auth))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("conflict"));
    }

    @Test
    void contentFirstReleaseRollbackClearsPointersAndAdminRoutesRequireRole() throws Exception {
        resetContent();
        String auth = contentAdmin();
        String user = bearer(createGuest());
        var pack = contentPack();
        importContent(user, pack).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("forbidden"));
        importContent(null, pack).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("unauthorized"));
        var imported = read(importContent(auth, pack).andExpect(status().isOk()));
        String id = imported.get("draft_id").stringValue();
        mvc.perform(contentRelease(id, "publish").header("Authorization", user)).andExpect(status().isForbidden());
        mvc.perform(contentRelease(id, "publish")).andExpect(status().isUnauthorized());
        mvc.perform(contentRelease(id, "publish").header("Authorization", auth)).andExpect(status().isOk());
        mvc.perform(contentRelease(id, "rollback").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("rolled_back"));
        assertThat(jdbc.queryForObject("select count(*) from lessons where published_version is not null", Integer.class))
                .isZero();
    }

    @Test
    void contentMigrationSeedsCoursesLevelsAndAllExerciseSchemas() {
        assertThat(jdbc.queryForList("select code || ':' || status from courses order by sort", String.class))
                .containsExactly("vi-ko:active", "vi-zh:coming_soon", "vi-en:coming_soon");
        assertThat(jdbc.queryForList("select code from levels order by sort", String.class))
                .containsExactly("l0", "l1", "l2", "l3");
        assertThat(jdbc.queryForObject("""
                select count(*) from exercise_types
                where min_app_version = '1.0.0' and jsonb_typeof(payload_schema) = 'object'
                """, Integer.class)).isEqualTo(25);
    }

    private static final String VERSIONED_LESSON = "vi-ko.l0.u1.l01";

    @Test
    void importingV2LeavesV1VisibleAndLessonActive() throws Exception {
        var releases = prepareSecondRelease();
        assertThat(visibleExercises()).isEqualTo(releases.v1Exercises());
        assertThat(contentVersion()).containsEntry("status", "active").containsEntry("version", 2)
                .containsEntry("published_version", 1);
        assertThat(jdbc.queryForObject("""
                select v.document ->> 'estimated_minutes' from lesson_versions v
                join lessons l on l.id = v.lesson_id and l.published_version = v.version
                where l.code = ?
                """, String.class, VERSIONED_LESSON)).isEqualTo("5");
    }

    @Test
    void publishingV2MovesThePointerAndPreservesV1ExerciseIds() throws Exception {
        var releases = prepareSecondRelease();
        publishContent(releases.auth(), releases.second());
        assertThat(contentVersion()).containsEntry("published_version", 2);
        assertThat(visibleExercises()).isNotEmpty().doesNotContainAnyElementsOf(releases.v1Exercises());
        assertThat(jdbc.queryForList("""
                select e.id from exercises e join lessons l on l.id = e.lesson_id
                where l.code = ? and e.lesson_version = 1 order by e.sort
                """, UUID.class, VERSIONED_LESSON)).isEqualTo(releases.v1Exercises());
        assertThat(jdbc.queryForObject("""
                select count(*) from exercise_targets t join exercises e on e.id = t.exercise_id
                join lessons l on l.id = e.lesson_id where l.code = ? and e.lesson_version = 1
                """, Integer.class, VERSIONED_LESSON)).isPositive();
    }

    @Test
    void rollingBackV2RestoresV1() throws Exception {
        var releases = prepareSecondRelease();
        publishContent(releases.auth(), releases.second());
        mvc.perform(contentRelease(releases.second(), "rollback").header("Authorization", releases.auth()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("rolled_back"));
        assertThat(contentVersion()).containsEntry("published_version", 1).containsEntry("version", 2);
        assertThat(visibleExercises()).isEqualTo(releases.v1Exercises());
    }

    @Test
    void rollingBackAnOlderPublishedReleaseReturnsConflict() throws Exception {
        var releases = prepareSecondRelease();
        publishContent(releases.auth(), releases.second());
        mvc.perform(contentRelease(releases.first(), "rollback").header("Authorization", releases.auth()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("conflict"));
        assertThat(contentVersion()).containsEntry("published_version", 2);
    }

    @Test
    void editorCanImportAndListButCannotPublishOrRollback() throws Exception {
        resetContent();
        var editor = createGuest();
        jdbc.update("update users set role = 'editor' where id = ?::uuid", userId(editor));
        var draft = read(importContent(bearer(editor), contentPack()).andExpect(status().isOk()))
                .get("draft_id").stringValue();
        mvc.perform(get("/v1/admin/content/releases").header("Authorization", bearer(editor)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(draft));
        mvc.perform(contentRelease(draft, "publish").header("Authorization", bearer(editor)))
                .andExpect(status().isForbidden());
        publishContent(contentAdmin(), draft);
        mvc.perform(contentRelease(draft, "rollback").header("Authorization", bearer(editor)))
                .andExpect(status().isForbidden());
    }

    private Releases prepareSecondRelease() throws Exception {
        resetContent();
        String auth = contentAdmin();
        var pack = contentPack();
        String first = read(importContent(auth, pack).andExpect(status().isOk())).get("draft_id").stringValue();
        publishContent(auth, first);
        var visible = visibleExercises();
        editContent(pack, "l0_u1/lesson_01.json", tree -> tree.put("estimated_minutes", 6));
        String second = read(importContent(auth, pack).andExpect(status().isOk())
                .andExpect(jsonPath("$.updated_lessons").value(1))).get("draft_id").stringValue();
        return new Releases(auth, first, second, visible);
    }

    private void publishContent(String auth, String release) throws Exception {
        mvc.perform(contentRelease(release, "publish").header("Authorization", auth)).andExpect(status().isOk());
    }

    private Map<String, Object> contentVersion() {
        return jdbc.queryForMap("select status, version, published_version from lessons where code = ?", VERSIONED_LESSON);
    }

    private List<UUID> visibleExercises() {
        return jdbc.queryForList("""
                select e.id from exercises e join lessons l on l.id = e.lesson_id
                where l.code = ? and e.lesson_version = l.published_version order by e.sort
                """, UUID.class, VERSIONED_LESSON);
    }

    private record Releases(String auth, String first, String second, List<UUID> v1Exercises) {}

    private void resetContent() {
        jdbc.update("truncate content_releases, units, lexemes, symbols, topics, media_assets cascade");
    }

    private List<Integer> contentCounts() {
        return jdbc.queryForObject("""
                select (select count(*) from units), (select count(*) from lessons), (select count(*) from exercises),
                       (select count(*) from senses), (select count(*) from symbols),
                       (select count(*) from media_assets), (select count(*) from content_releases)
                """, (rs, row) -> List.of(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4),
                rs.getInt(5), rs.getInt(6), rs.getInt(7)));
    }

    private String contentAdmin() throws Exception {
        var guest = createGuest();
        jdbc.update("update users set role = 'admin' where id = ?::uuid", userId(guest));
        return bearer(guest);
    }

    private Map<String, byte[]> contentPack() throws Exception {
        var pack = new LinkedHashMap<String, byte[]>();
        for (String name : List.of("lexicon.json", "l0_u1/unit.json", "l0_u1/lesson_01.json",
                "l0_u1/lesson_02.json", "l0_u1/lesson_07.json", "l1_u1/unit.json", "l1_u1/lesson_02.json",
                "l1_u1/lesson_04.json", "l1_u3/unit.json", "l1_u3/lesson_02.json")) {
            try (var input = getClass().getResourceAsStream("/content/vi-ko/" + name)) {
                pack.put(name, Objects.requireNonNull(input).readAllBytes());
            }
        }
        return pack;
    }

    private void editContent(Map<String, byte[]> pack, String name,
                             Consumer<ObjectNode> change) {
        var tree = (ObjectNode) jsonMapper.readTree(pack.get(name));
        change.accept(tree);
        pack.put(name, jsonMapper.writeValueAsBytes(tree));
    }

    private ResultActions importContent(String auth, Map<String, byte[]> pack) throws Exception {
        var request = multipart("/v1/admin/content/import");
        pack.forEach((name, bytes) -> {
            String basename = name.substring(name.lastIndexOf('/') + 1);
            request.file(new MockMultipartFile(
                    basename, basename, MediaType.APPLICATION_JSON_VALUE, bytes));
        });
        if (auth != null) {
            request.header("Authorization", auth);
        }
        return mvc.perform(request);
    }

    private static MockHttpServletRequestBuilder contentRelease(
            String id, String action) {
        return post("/v1/admin/content/releases/{id}/{action}", id, action);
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

    private String startUpgrade(JsonNode guest, String email) throws Exception {
        events.clear();
        upgrade(guest, email).andExpect(status().isAccepted());
        return sentCode("verify_email");
    }

    private void register(JsonNode guest, String email) throws Exception {
        verifyUpgrade(guest, startUpgrade(guest, email)).andExpect(status().isOk());
    }

    private String sentCode(String purpose) {
        String code = events.stream(EmailCodeDelivery.Requested.class)
                .filter(event -> event.purpose().equals(purpose)).findFirst().orElseThrow().code();
        assertThat(code).matches("[0-9]{6}");
        return code;
    }

    private void ageLastSend(String userId) {
        jdbc.update("""
                update email_codes set created_at = created_at - interval '61 seconds'
                where user_id = ?::uuid
                """, userId);
    }

    private ResultActions verifyUpgrade(JsonNode guest, String code) throws Exception {
        return mvc.perform(post("/v1/auth/upgrade/email/verify").header("Authorization", bearer(guest))
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(Map.of("code", code))));
    }

    private ResultActions resend(JsonNode guest) throws Exception {
        return mvc.perform(post("/v1/auth/upgrade/email/resend").header("Authorization", bearer(guest)));
    }

    private void checkProfileForGuestWithProgress(JsonNode guest, int xp) throws Exception {
        mvc.perform(get("/v1/me").header("Authorization", bearer(guest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.is_guest").value(true))
                .andExpect(jsonPath("$.stats.total_xp").value(xp));
    }

    private static String userId(JsonNode guest) {
        return guest.get("user").get("id").stringValue();
    }

    private ResultActions login(String email, String password) throws Exception {
        return loginFrom(email, password, "203.0.113." + Math.floorMod(email.hashCode(), 200));
    }

    private ResultActions loginFrom(String email, String password, String ip) throws Exception {
        return mvc.perform(post("/v1/auth/login").header("X-Platform", "ios")
                .header("X-Forwarded-For", UUID.randomUUID().toString())
                .with(request -> { request.setRemoteAddr(ip); return request; })
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(Map.of("email", email, "password", password))));
    }

    private ResultActions forgot(String email) throws Exception {
        return mvc.perform(post("/v1/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(Map.of("email", email))));
    }

    private ResultActions reset(String email, String code) throws Exception {
        return mvc.perform(post("/v1/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(Map.of("email", email, "code", code, "password", NEW_PASSWORD))));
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