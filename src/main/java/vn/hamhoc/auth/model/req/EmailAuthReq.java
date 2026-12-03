package vn.hamhoc.auth.model.req;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class EmailAuthReq {

    private EmailAuthReq() {}

    public record Upgrade(
            @NotBlank(message = "Cần cung cấp email")
            @Email(message = "Email không hợp lệ")
            @Size(max = 255, message = "Email quá dài") String email,
            @NotBlank(message = "Cần cung cấp mật khẩu")
            @Size(min = 8, max = 72, message = "Mật khẩu phải dài từ 8 đến 72 ký tự")
            String password
    ) {}

    public record Login(
            @NotBlank(message = "Cần cung cấp email")
            @Email(message = "Email không hợp lệ")
            @Size(max = 255, message = "Email quá dài") String email,
            @NotBlank(message = "Cần cung cấp mật khẩu")
            @Size(max = 72, message = "Mật khẩu quá dài") String password
    ) {}

    public record Forgot(
            @NotBlank(message = "Cần cung cấp email")
            @Email(message = "Email không hợp lệ")
            @Size(max = 255, message = "Email quá dài") String email
    ) {}

    public record Verification(
            @NotBlank(message = "Cần cung cấp mã xác nhận")
            @Pattern(regexp = "[0-9]{6}", message = "Mã xác nhận phải có 6 chữ số") String code
    ) {}

    public record Reset(
            @NotBlank(message = "Cần cung cấp email")
            @Email(message = "Email không hợp lệ")
            @Size(max = 255, message = "Email quá dài") String email,
            @NotBlank(message = "Cần cung cấp mã đặt lại mật khẩu")
            @Pattern(regexp = "[0-9]{6}", message = "Mã đặt lại mật khẩu phải có 6 chữ số") String code,
            @NotBlank(message = "Cần cung cấp mật khẩu mới")
            @Size(min = 8, max = 72, message = "Mật khẩu phải dài từ 8 đến 72 ký tự")
            String password
    ) {}

    public record Logout(
            @Size(max = 256, message = "Mã làm mới quá dài") String refreshToken,
            Boolean allDevices
    ) {}
}
