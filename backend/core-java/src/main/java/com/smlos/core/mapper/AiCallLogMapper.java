package com.smlos.core.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smlos.core.entity.AiCallLog;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

public interface AiCallLogMapper extends BaseMapper<AiCallLog> {

    @Select("""
            SELECT COALESCE(SUM(total_tokens), 0)
            FROM ai_call_log
            WHERE user_id = #{userId}
              AND scope = #{scope}
              AND status = 'SUCCESS'
              AND created_at >= #{since}
            """)
    long sumTokensSince(
            @Param("userId") Long userId,
            @Param("scope") String scope,
            @Param("since") LocalDateTime since
    );

    @Select("""
            SELECT COALESCE(SUM(total_tokens), 0)
            FROM ai_call_log
            WHERE user_id = #{userId}
              AND provider_id = #{providerId}
              AND status = 'SUCCESS'
              AND created_at >= #{since}
            """)
    long sumProviderTokensSince(
            @Param("userId") Long userId,
            @Param("providerId") Long providerId,
            @Param("since") LocalDateTime since
    );
}
