package vn.hamhoc.auth.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import vn.hamhoc.auth.model.entity.UserEntity;

import java.time.Instant;
import java.util.UUID;

@Mapper
public interface UserRepository {

    int insert(UserEntity user);

    int insertDefaultSettings(@Param("userId") UUID userId);

    int insertDefaultStats(@Param("userId") UUID userId);

    int insertDefaultWallet(@Param("userId") UUID userId, @Param("now") Instant now);

    UserEntity lockById(@Param("userId") UUID userId);

    UUID lockByRefreshTokenHash(@Param("tokenHash") String tokenHash);

    int markDeleted(@Param("userId") UUID userId, @Param("now") Instant now);

    UserEntity findById(@Param("userId") UUID userId);

    int updateLastActiveAt(@Param("userId") UUID userId, @Param("now") Instant now);
}