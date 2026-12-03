package vn.hamhoc.user.controller.v1;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.hamhoc.common.security.AuthUser;
import vn.hamhoc.user.model.resp.MeResp;
import vn.hamhoc.user.service.MeService;

@RestController
public class MeController {

    private final MeService meService;

    public MeController(MeService meService) {
        this.meService = meService;
    }

    @GetMapping("/v1/me")
    public MeResp getMe(@AuthenticationPrincipal AuthUser user) {
        return meService.getMe(user.userId());
    }

    @DeleteMapping("/v1/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMe(@AuthenticationPrincipal AuthUser user) {
        meService.deleteMe(user.userId());
    }
}
