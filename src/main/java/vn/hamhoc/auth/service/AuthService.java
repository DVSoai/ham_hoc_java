package vn.hamhoc.auth.service;

import vn.hamhoc.auth.model.resp.GuestResp;
import vn.hamhoc.auth.model.resp.TokenResp;

public interface AuthService {

    GuestResp createGuest(String timezone, String platform, String appVersion);

    TokenResp refresh(String refreshToken);
}