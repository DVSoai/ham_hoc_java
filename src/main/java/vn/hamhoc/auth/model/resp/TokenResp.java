package vn.hamhoc.auth.model.resp;

public record TokenResp(
        String accessToken,
        String refreshToken,
        long expiresIn
) {
}