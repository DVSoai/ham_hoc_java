package vn.hamhoc.auth.model.req;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RefreshTokenReq(
        @NotBlank(message = "Cần cung cấp mã làm mới")
        @Size(max = 256, message = "Mã làm mới quá dài") String refreshToken
) {}
