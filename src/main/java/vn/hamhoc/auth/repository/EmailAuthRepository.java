package vn.hamhoc.auth.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.UUID;

@Mapper
public interface EmailAuthRepository {

    record Credential(UUID userId, String passwordHash) {}
    record EmailCode(UUID id, String email, String codeHash, String passwordHash,
                     int attempts, Instant expiresAt, Instant usedAt) {}

    Credential findCredential(@Param("email") String email);

    UUID findConfirmedOwner(@Param("email") String email);

    int verifyEmail(@Param("userId") UUID userId, @Param("email") String email,
                    @Param("passwordHash") String passwordHash, @Param("now") Instant now);

    int insertIdentity(@Param("id") UUID id, @Param("userId") UUID userId,
                       @Param("email") String email, @Param("now") Instant now);

    void lockEmail(@Param("email") String email);

    boolean canSend(@Param("userId") UUID userId, @Param("email") String email,
                    @Param("hourAgo") Instant hourAgo, @Param("minuteAgo") Instant minuteAgo);

    int insertCode(@Param("id") UUID id, @Param("userId") UUID userId,
                   @Param("email") String email, @Param("purpose") String purpose,
                   @Param("codeHash") String codeHash, @Param("passwordHash") String passwordHash,
                   @Param("expiresAt") Instant expiresAt, @Param("now") Instant now);

    EmailCode findLatestCode(@Param("userId") UUID userId, @Param("purpose") String purpose);

    int failCode(@Param("id") UUID id, @Param("now") Instant now);

    int invalidateCodes(@Param("userId") UUID userId, @Param("purpose") String purpose,
                        @Param("now") Instant now);

    int updatePassword(@Param("userId") UUID userId, @Param("passwordHash") String passwordHash,
                       @Param("now") Instant now);

    int deleteIdentities(@Param("userId") UUID userId);

    int deleteCodes(@Param("userId") UUID userId);

    int purgeCodes(@Param("cutoff") Instant cutoff);
}
