package vn.hamhoc.auth.controller.v1;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.hamhoc.auth.model.req.CreateGuestReq;
import vn.hamhoc.auth.model.req.RefreshTokenReq;
import vn.hamhoc.auth.model.resp.GuestResp;
import vn.hamhoc.auth.model.resp.TokenResp;
import vn.hamhoc.auth.service.AuthService;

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
    public TokenResp refresh(@RequestBody RefreshTokenReq request) {
        return authService.refresh(request.refreshToken());
    }
}