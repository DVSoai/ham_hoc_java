package vn.hamhoc.auth.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;

@Mapper
public interface LoginAttemptRepository {

    void lock(@Param("scope") String scope, @Param("subject") String subject);

    boolean isLocked(@Param("scope") String scope, @Param("subject") String subject,
                     @Param("now") Instant now);

    boolean fail(@Param("scope") String scope, @Param("subject") String subject,
                 @Param("now") Instant now, @Param("windowStart") Instant windowStart,
                 @Param("lockUntil") Instant lockUntil);

    int clearEmail(@Param("email") String email);
}
