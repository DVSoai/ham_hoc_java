package vn.hamhoc.common.error;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
    BAD_REQUEST("bad_request", HttpStatus.BAD_REQUEST,
            "Yêu cầu không hợp lệ"),
    METHOD_NOT_ALLOWED("method_not_allowed", HttpStatus.METHOD_NOT_ALLOWED,
            "Phương thức HTTP không được hỗ trợ"),
    UNSUPPORTED_MEDIA_TYPE("unsupported_media_type", HttpStatus.UNSUPPORTED_MEDIA_TYPE,
            "Định dạng nội dung không được hỗ trợ"),
    INVALID_CREDENTIALS("invalid_credentials", HttpStatus.UNAUTHORIZED,
            "Email hoặc mật khẩu không đúng"),
    CODE_INVALID("code_invalid", HttpStatus.UNPROCESSABLE_ENTITY,
            "Mã xác nhận không đúng"),
    CODE_EXPIRED("code_expired", HttpStatus.UNPROCESSABLE_ENTITY,
            "Mã đã hết hạn, vui lòng gửi lại mã"),
    ACCOUNT_LOCKED("account_locked", HttpStatus.FORBIDDEN,
            "Tài khoản đã bị khóa"),
    IDENTITY_IN_USE("identity_in_use", HttpStatus.CONFLICT,
            "Email này đã được liên kết với một tài khoản khác"),
    UNAUTHORIZED("unauthorized", HttpStatus.UNAUTHORIZED,
            "Vui lòng đăng nhập để tiếp tục"),
    REFRESH_INVALID("refresh_invalid", HttpStatus.UNAUTHORIZED,
            "Phiên đăng nhập đã hết hạn, vui lòng đăng nhập lại"),
    FORBIDDEN("forbidden", HttpStatus.FORBIDDEN,
            "Bạn không có quyền thực hiện thao tác này"),
    NOT_FOUND("not_found", HttpStatus.NOT_FOUND,
            "Không tìm thấy thông tin yêu cầu"),
    CONFLICT("conflict", HttpStatus.CONFLICT,
            "Dữ liệu bị trùng hoặc xung đột"),
    VALIDATION_FAILED("validation_failed", HttpStatus.UNPROCESSABLE_ENTITY,
            "Thông tin đã nhập không hợp lệ"),
    UPGRADE_REQUIRED("upgrade_required", HttpStatus.UPGRADE_REQUIRED,
            "Vui lòng cập nhật ứng dụng để tiếp tục học"),
    TOO_MANY_REQUESTS("too_many_requests", HttpStatus.TOO_MANY_REQUESTS,
            "Bạn đã gửi quá nhiều yêu cầu, vui lòng thử lại sau"),
    INTERNAL_ERROR("internal_error", HttpStatus.INTERNAL_SERVER_ERROR,
            "Có lỗi xảy ra, vui lòng thử lại sau");

    private final String code;
    private final HttpStatus status;
    private final String defaultMessage;

    ErrorCode(String code, HttpStatus status, String defaultMessage) {
        this.code = code;
        this.status = status;
        this.defaultMessage = defaultMessage;
    }

    public String code() {
        return code;
    }

    public HttpStatus status() {
        return status;
    }

    public String defaultMessage() {
        return defaultMessage;
    }
}