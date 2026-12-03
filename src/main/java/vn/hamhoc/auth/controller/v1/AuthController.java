package vn.hamhoc.auth.controller.v1;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.hamhoc.auth.model.req.CreateGuestReq;
import vn.hamhoc.auth.model.req.RefreshTokenReq;
import vn.hamhoc.auth.model.req.EmailAuthReq;
import vn.hamhoc.auth.model.resp.GuestResp;
import vn.hamhoc.auth.model.resp.TokenResp;
import vn.hamhoc.auth.service.AuthService;

import java.util.Map;
import vn.hamhoc.common.security.AuthUser;

@RestController
@RequestMapping("/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/guest")
    @ResponseStatus(HttpStatus.CREATED)
    public GuestResp createGuest(
            @RequestBody(required = false) CreateGuestReq request,
            @RequestHeader(value = "X-Platform", required = false) String platform,
            @RequestHeader(value = "X-App-Version", required = false) String appVersion
    ) {
        String timezone = request == null ? null : request.timezone();
        return authService.createGuest(timezone, platform, appVersion);
    }

    @PostMapping("/refresh")
    public TokenResp refresh(@Valid @RequestBody RefreshTokenReq request) {
        return authService.refresh(request.refreshToken());
    }

    @PostMapping("/upgrade/email")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Integer> upgradeEmail(
            @AuthenticationPrincipal AuthUser user,
            @Valid @RequestBody EmailAuthReq.Upgrade request
    ) {
        authService.upgradeEmail(user.userId(), request.email(), request.password());
        return codeTiming();
    }

    @PostMapping("/upgrade/email/verify")
    public GuestResp.GuestUser verifyUpgradeEmail(
            @AuthenticationPrincipal AuthUser user,
            @Valid @RequestBody EmailAuthReq.Verification request
    ) {
        authService.verifyUpgradeEmail(user.userId(), request.code());
        return new GuestResp.GuestUser(user.userId(), false);
    }

    @PostMapping("/upgrade/email/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Integer> resendUpgradeEmail(@AuthenticationPrincipal AuthUser user) {
        authService.resendUpgradeEmail(user.userId());
        return codeTiming();
    }

    private Map<String, Integer> codeTiming() {
        return Map.of("expires_in", 600, "resend_after", 60);
    }

    @PostMapping("/login")
    public TokenResp login(
            @Valid @RequestBody EmailAuthReq.Login request,
            HttpServletRequest servletRequest,
            @RequestHeader(value = "X-Platform", required = false) String platform,
            @RequestHeader(value = "X-App-Version", required = false) String appVersion
    ) {
        return authService.login(request.email(), request.password(), platform, appVersion,
                servletRequest.getRemoteAddr());
    }

    @PostMapping("/forgot-password")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void forgotPassword(@Valid @RequestBody EmailAuthReq.Forgot request) {
        authService.forgotPassword(request.email());
    }

    @PostMapping("/reset-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@Valid @RequestBody EmailAuthReq.Reset request) {
        authService.resetPassword(request.email(), request.code(), request.password());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(
            @AuthenticationPrincipal AuthUser user,
            @Valid @RequestBody EmailAuthReq.Logout request
    ) {
        authService.logout(user.userId(), request.refreshToken(), Boolean.TRUE.equals(request.allDevices()));
    }
}
