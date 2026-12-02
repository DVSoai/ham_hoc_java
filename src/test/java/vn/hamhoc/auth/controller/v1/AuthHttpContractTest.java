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
import vn.hamhoc.auth.model.resp.GuestResp;
import vn.hamhoc.auth.service.AuthService;
import vn.hamhoc.common.config.AppProperties;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;
import vn.hamhoc.common.security.JwtService;
import vn.hamhoc.common.security.SecurityConfig;
import vn.hamhoc.common.security.SecurityErrorWriter;
import vn.hamhoc.user.controller.v1.MeController;
import vn.hamhoc.user.service.MeService;

import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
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
}