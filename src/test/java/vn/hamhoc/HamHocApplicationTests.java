package vn.hamhoc;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class HamHocApplicationTests {

    @Container
    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer("postgres:16");

    @DynamicPropertySource
    static void configureTestEnvironment(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("hamhoc.jwt.secret", () -> "test-only-signing-key-".repeat(2));
        registry.add("hamhoc.app.min-version", () -> "1.0.0");
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcTemplate jdbc;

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