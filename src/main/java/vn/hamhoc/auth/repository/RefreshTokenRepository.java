package vn.hamhoc.auth.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import vn.hamhoc.auth.model.entity.RefreshTokenEntity;

import java.time.Instant;
import java.util.UUID;

@Mapper
public interface RefreshTokenRepository {

    int insert(RefreshTokenEntity token);

    RefreshTokenEntity findByHashForUpdate(@Param("tokenHash") String tokenHash);

    int revoke(
            @Param("id") UUID id,
            @Param("replacementId") UUID replacementId,
            @Param("now") Instant now
    );

    UUID findDeviceForUser(@Param("tokenHash") String tokenHash, @Param("userId") UUID userId);

    int revokeAllForUser(@Param("userId") UUID userId, @Param("now") Instant now);

    int revokeAllActiveForDevice(
            @Param("deviceId") UUID deviceId,
            @Param("now") Instant now
    );
}