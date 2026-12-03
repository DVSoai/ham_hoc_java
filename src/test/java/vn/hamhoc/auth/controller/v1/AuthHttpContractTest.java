package vn.hamhoc.auth.controller.v1;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import vn.hamhoc.auth.model.entity.UserEntity;
import vn.hamhoc.auth.model.resp.GuestResp;
import vn.hamhoc.auth.repository.UserRepository;
import vn.hamhoc.auth.model.resp.TokenResp;
import vn.hamhoc.auth.service.AuthService;
import vn.hamhoc.common.config.AppProperties;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;
import vn.hamhoc.common.security.AuthUser;
import vn.hamhoc.common.security.JwtService;
import vn.hamhoc.common.security.SecurityConfig;
import vn.hamhoc.common.security.SecurityErrorWriter;
import vn.hamhoc.user.controller.v1.MeController;
import vn.hamhoc.user.service.MeService;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = {AuthController.class, MeController.class},
        properties = "hamhoc.app.min-version=1.0.0"
)
@EnableConfigurationProperties(AppProperties.class)
@EnableWebSecurity
@Import({SecurityConfig.class, SecurityErrorWriter.class})
class AuthHttpContractTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private MeService meService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private UserRepository users;

    @Test
    void meWithoutTokenReturnsUnauthorizedJson() throws Exception {
        mvc.perform(get("/v1/me").header("X-Request-Id", "test-401"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Request-Id", "test-401"))
                .andExpect(content().json("""
                        {"error":{"code":"unauthorized","message":"Vui lòng đăng nhập để tiếp tục"}}
                        """));

        verifyNoInteractions(meService);
    }

    @Test
    void guestValidationErrorReturnsUnprocessableJson() throws Exception {
        when(authService.createGuest(null, null, null))
                .thenThrow(new ApiException(
                        ErrorCode.VALIDATION_FAILED,
                        "Nền tảng ứng dụng phải là android hoặc ios"));

        mvc.perform(post("/v1/auth/guest")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(content().json("""
                        {"error":{"code":"validation_failed","message":"Nền tảng ứng dụng phải là android hoặc ios"}}
                        """));
    }

    @Test
    void oldAppReceivesUpgradeRequiredBeforeAuthentication() throws Exception {
        mvc.perform(get("/v1/me").header("X-App-Version", "0.9.0"))
                .andExpect(status().isUpgradeRequired())
                .andExpect(content().json("""
                        {"error":{"code":"upgrade_required","message":"Vui lòng cập nhật ứng dụng để tiếp tục học"}}
                        """));

        verifyNoInteractions(jwtService, meService);
    }

    @Test
    void malformedAppVersionDoesNotBlockRefresh() throws Exception {
        when(authService.refresh("old-refresh"))
                .thenReturn(new TokenResp("new-access", "new-refresh", 900));

        mvc.perform(post("/v1/auth/refresh")
                        .header("X-App-Version", "1.0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refresh_token":"old-refresh"}
                                """))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"access_token":"new-access","refresh_token":"new-refresh","expires_in":900}
                        """, JsonCompareMode.STRICT));
    }

    @Test
    void wrongMethodKeepsStatusAndAllowHeader() throws Exception {
        authenticate();

        mvc.perform(post("/v1/me").header("Authorization", "Bearer test-access"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", containsString("GET")))
                .andExpect(content().json("""
                        {"error":{"code":"method_not_allowed","message":"Phương thức HTTP không được hỗ trợ"}}
                        """, JsonCompareMode.STRICT));
    }

    @Test
    void unsupportedContentTypeKeepsStatusAndAcceptHeader() throws Exception {
        mvc.perform(post("/v1/auth/guest")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("not-json"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(header().string("Accept", containsString("application/json")))
                .andExpect(content().json("""
                        {"error":{"code":"unsupported_media_type","message":"Định dạng nội dung không được hỗ trợ"}}
                        """, JsonCompareMode.STRICT));
    }

    @Test
    void replacesInvalidRequestIds() throws Exception {
        for (String invalidId : new String[]{"bad/id", "a".repeat(65)}) {
            mvc.perform(get("/v1/me").header("X-Request-Id", invalidId))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("X-Request-Id", matchesPattern(
                            "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")));
        }
    }

    @Test
    void guestResponseUsesSnakeCase() throws Exception {
        UUID userId = UUID.fromString("070687f7-8960-44b0-98d9-96fb64de51ba");
        when(authService.createGuest(null, "android", null))
                .thenReturn(new GuestResp(
                        "test-access", "test-refresh", 900,
                        new GuestResp.GuestUser(userId, true)));

        mvc.perform(post("/v1/auth/guest")
                        .header("X-Platform", "android")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isCreated())
                .andExpect(content().json("""
                        {
                          "access_token": "test-access",
                          "refresh_token": "test-refresh",
                          "expires_in": 900,
                          "user": {
                            "id": "070687f7-8960-44b0-98d9-96fb64de51ba",
                            "is_guest": true
                          }
                        }
                        """, JsonCompareMode.STRICT));
    }

    @Test
    void refreshRejectsBlankTokensWith422() throws Exception {
        mvc.perform(post("/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refresh_token":" "}
                                """))
                .andExpect(status().isUnprocessableContent());
        verifyNoInteractions(authService);
    }

    @Test
    void emailUpgradeRequiresAuthenticationAndKeepsUserId() throws Exception {
        String body = """
                {"email":"person@example.com","password":"password1"}
                """;
        mvc.perform(post("/v1/auth/upgrade/email").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());

        UUID userId = authenticate();
        mvc.perform(post("/v1/auth/upgrade/email").header("Authorization", "Bearer test-access")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andExpect(content().json("""
                        {"expires_in":600,"resend_after":60}
                        """, JsonCompareMode.STRICT));
        verify(authService).upgradeEmail(userId, "person@example.com", "password1");

        mvc.perform(post("/v1/auth/upgrade/email/verify").header("Authorization", "Bearer test-access")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"code":"012345"}
                                """))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"id":"%s","is_guest":false}
                        """.formatted(userId), JsonCompareMode.STRICT));
        verify(authService).verifyUpgradeEmail(userId, "012345");
        mvc.perform(post("/v1/auth/upgrade/email/resend").header("Authorization", "Bearer test-access"))
                .andExpect(status().isAccepted());
        verify(authService).resendUpgradeEmail(userId);
    }

    @Test
    void loginUsesPublicTokenContractAndMapsInvalidCredentials() throws Exception {
        when(authService.login("person@example.com", "password1", "ios", null, "127.0.0.1"))
                .thenReturn(new TokenResp("access", "refresh", 900));
        when(authService.login("person@example.com", "wrong", "ios", null, "127.0.0.1"))
                .thenThrow(new ApiException(ErrorCode.INVALID_CREDENTIALS));
        mvc.perform(post("/v1/auth/login").header("X-Platform", "ios")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"person@example.com","password":"password1"}
                                """))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"access_token":"access","refresh_token":"refresh","expires_in":900}
                        """, JsonCompareMode.STRICT));
        mvc.perform(post("/v1/auth/login").header("X-Platform", "ios")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"person@example.com","password":"wrong"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(content().json("""
                        {"error":{"code":"invalid_credentials","message":"Email hoặc mật khẩu không đúng"}}
                        """, JsonCompareMode.STRICT));
    }

    @Test
    void forgotAndResetArePublicAndValidateInput() throws Exception {
        mvc.perform(post("/v1/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"person@example.com"}
                                """))
                .andExpect(status().isAccepted())
                .andExpect(content().string(""));
        verify(authService).forgotPassword("person@example.com");

        mvc.perform(post("/v1/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"person@example.com","code":"012345","password":"password1"}
                                """))
                .andExpect(status().isNoContent());
        verify(authService).resetPassword("person@example.com", "012345", "password1");

        mvc.perform(post("/v1/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"person@example.com","code":" ","password":"password1"}
                                """))
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void logoutAndDeleteRequireAuthentication() throws Exception {
        String body = """
                {"all_devices":true}
                """;
        mvc.perform(post("/v1/auth/logout").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete("/v1/me")).andExpect(status().isUnauthorized());

        UUID userId = authenticate();
        mvc.perform(post("/v1/auth/logout").header("Authorization", "Bearer test-access")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/v1/me").header("Authorization", "Bearer test-access"))
                .andExpect(status().isNoContent());
        verify(authService).logout(userId, null, true);
        verify(meService).deleteMe(userId);
    }

    private UUID authenticate() {
        UUID userId = UUID.randomUUID();
        when(jwtService.readAccessToken("test-access"))
                .thenReturn(Optional.of(new AuthUser(userId, "learner", true)));
        when(users.findById(userId)).thenReturn(new UserEntity(
                userId, "learner", true, "active", "Asia/Ho_Chi_Minh", Instant.EPOCH));
        return userId;
    }
}
