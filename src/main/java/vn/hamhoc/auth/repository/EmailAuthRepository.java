package vn.hamhoc.auth.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.UUID;

@Mapper
public interface EmailAuthRepository {

    record Credential(UUID userId, String passwordHash) {}
    record EmailCode(UUID id, String email, String codeHash, Instant expiresAt) {}

    Credential findCredential(@Param("email") String email);

    int stageUpgrade(@Param("userId") UUID userId, @Param("email") String email,
                     @Param("passwordHash") String passwordHash);

    String pendingEmail(@Param("userId") UUID userId);

    int verifyEmail(@Param("userId") UUID userId, @Param("email") String email,
                    @Param("now") Instant now);

    int insertIdentity(@Param("id") UUID id, @Param("userId") UUID userId,
                       @Param("email") String email);

    void lockSendAddress(@Param("email") String email, @Param("purpose") String purpose);

    boolean canSend(@Param("userId") UUID userId, @Param("email") String email,
                    @Param("purpose") String purpose, @Param("hourAgo") Instant hourAgo,
                    @Param("minuteAgo") Instant minuteAgo);

    int insertCode(@Param("id") UUID id, @Param("userId") UUID userId,
                   @Param("email") String email, @Param("purpose") String purpose,
                   @Param("codeHash") String codeHash, @Param("expiresAt") Instant expiresAt,
                   @Param("now") Instant now);

    EmailCode findCurrentCode(@Param("userId") UUID userId, @Param("purpose") String purpose);

    int failCode(@Param("id") UUID id, @Param("now") Instant now);

    int invalidateCodes(@Param("userId") UUID userId, @Param("purpose") String purpose,
                        @Param("now") Instant now);

    int updatePassword(@Param("userId") UUID userId, @Param("passwordHash") String passwordHash);

    int deleteEmailIdentity(@Param("userId") UUID userId);
}
