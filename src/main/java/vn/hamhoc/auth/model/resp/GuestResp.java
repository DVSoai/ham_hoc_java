package vn.hamhoc.auth.model.resp;

import java.util.UUID;

public record GuestResp(
        String accessToken,
        String refreshToken,
        long expiresIn,
        GuestUser user
) {
    public record GuestUser(UUID id, boolean isGuest) {
    }
}