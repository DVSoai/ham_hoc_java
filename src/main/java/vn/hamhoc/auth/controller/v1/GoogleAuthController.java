package vn.hamhoc.auth.controller.v1;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.hamhoc.auth.model.resp.GuestResp;
import vn.hamhoc.auth.model.resp.TokenResp;
import vn.hamhoc.auth.service.impl.GoogleAuthService;
import vn.hamhoc.common.security.AuthUser;

@RestController
@RequestMapping("/v1/auth")
public class GoogleAuthController {

    private final GoogleAuthService service;

    public GoogleAuthController(GoogleAuthService service) {
        this.service = service;
    }

    @PostMapping("/upgrade/google")
    public GuestResp.GuestUser upgrade(@AuthenticationPrincipal AuthUser user, @RequestBody GoogleToken request,
                                       HttpServletRequest servletRequest) {
        service.upgrade(user.userId(), request.idToken(), servletRequest.getRemoteAddr());
        return new GuestResp.GuestUser(user.userId(), false);
    }

    @PostMapping("/login/google")
    public TokenResp login(@RequestBody GoogleToken request, HttpServletRequest servletRequest,
                           @RequestHeader(value = "X-Platform", required = false) String platform,
                           @RequestHeader(value = "X-App-Version", required = false) String appVersion) {
        return service.login(request.idToken(), servletRequest.getRemoteAddr(), platform, appVersion);
    }

    public record GoogleToken(String idToken) {
        @Override
        public String toString() {
            return "GoogleToken[redacted]";
        }
    }
}
