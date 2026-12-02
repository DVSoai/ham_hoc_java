package vn.hamhoc.auth.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import vn.hamhoc.auth.model.entity.DeviceEntity;

import java.time.Instant;
import java.util.UUID;

@Mapper
public interface DeviceRepository {

    int insert(DeviceEntity device);

    UUID lockByRefreshTokenHash(@Param("tokenHash") String tokenHash);

    int updateLastSeenAt(
            @Param("deviceId") UUID deviceId,
            @Param("now") Instant now
    );
}