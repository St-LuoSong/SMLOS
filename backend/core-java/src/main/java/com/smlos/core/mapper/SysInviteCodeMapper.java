package com.smlos.core.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smlos.core.entity.SysInviteCode;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

public interface SysInviteCodeMapper extends BaseMapper<SysInviteCode> {

    @Update("""
            UPDATE sys_invite_code
            SET used_count = used_count + 1
            WHERE id = #{id}
              AND enabled = 1
              AND used_count < max_uses
              AND (expires_at IS NULL OR expires_at > #{now})
            """)
    int consumeIfAvailable(@Param("id") Long id, @Param("now") LocalDateTime now);
}
