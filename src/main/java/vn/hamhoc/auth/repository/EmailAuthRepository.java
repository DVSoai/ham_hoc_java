package vn.hamhoc.auth.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.UUID;

@Mapper
public interface EmailAuthRepository {

    record Credential(UUID userId, String passwordHash) {}

    Credential findCredential(@Param("email") String email);

    int upgradeGuest(@Param("userId") UUID userId, @Param("email") String email,
                     @Param("passwordHash") String passwordHash);

    int insertIdentity(@Param("id") UUID id, @Param("userId") UUID userId,
                       @Param("email") String email);

    int insertReset(@Param("id") UUID id, @Param("userId") UUID userId,
                    @Param("tokenHash") String tokenHash, @Param("expiresAt") Instant expiresAt);

    UUID findResetUser(@Param("tokenHash") String tokenHash);

    int consumeReset(@Param("userId") UUID userId, @Param("tokenHash") String tokenHash,
                     @Param("now") Instant now);

    int invalidateResets(@Param("userId") UUID userId, @Param("now") Instant now);

    int updatePassword(@Param("userId") UUID userId, @Param("passwordHash") String passwordHash);
}
