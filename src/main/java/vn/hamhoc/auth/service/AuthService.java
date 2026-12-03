package vn.hamhoc.auth.service;

import java.util.UUID;

import vn.hamhoc.auth.model.resp.GuestResp;
import vn.hamhoc.auth.model.resp.TokenResp;

public interface AuthService {

    GuestResp createGuest(String timezone, String platform, String appVersion);

    TokenResp refresh(String refreshToken);

    void upgradeEmail(UUID userId, String email, String password);

    TokenResp login(String email, String password, String platform, String appVersion);

    void forgotPassword(String email);

    void resetPassword(String token, String password);

    void logout(UUID userId, String refreshToken, boolean allDevices);
}