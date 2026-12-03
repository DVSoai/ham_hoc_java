package vn.hamhoc.auth.service;

public interface LoginAttemptLimiter {

    boolean isLocked(String email, String ip);
    boolean isIpLocked(String ip);

    boolean recordFailure(String email, String ip);
    boolean recordIpFailure(String ip);

    void clearEmail(String email);
}
