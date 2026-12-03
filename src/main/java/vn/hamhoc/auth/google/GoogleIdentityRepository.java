package vn.hamhoc.auth.google;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.UUID;

@Mapper
public interface GoogleIdentityRepository {

    @Select("""
            select user_id from user_identities
            where provider = 'google' and provider_uid = #{subject}
            """)
    UUID findOwner(String subject);

    @Update("""
            update users set is_guest = false, email = #{email}, email_verified_at = #{now},
                display_name = coalesce(nullif(btrim(display_name), ''), left(#{name,jdbcType=VARCHAR}, 80)),
                updated_at = #{now}
            where id = #{userId,jdbcType=OTHER} and status = 'active' and is_guest
            """)
    int upgrade(@Param("userId") UUID userId, @Param("email") String email,
                @Param("name") String name, @Param("now") Instant now);

    @Insert("""
            insert into user_identities (id, user_id, provider, provider_uid, email, created_at)
            values (#{id,jdbcType=OTHER}, #{userId,jdbcType=OTHER}, 'google', #{subject}, #{email}, #{now})
            """)
    void insert(@Param("id") UUID id, @Param("userId") UUID userId,
                @Param("subject") String subject, @Param("email") String email, @Param("now") Instant now);
}
