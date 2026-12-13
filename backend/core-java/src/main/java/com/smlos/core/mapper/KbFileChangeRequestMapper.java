package com.smlos.core.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smlos.core.entity.KbFileChangeRequest;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface KbFileChangeRequestMapper extends BaseMapper<KbFileChangeRequest> {

    @Update("""
            UPDATE kb_file_change_request
               SET status = #{targetStatus},
                   reviewer_user_id = #{reviewerUserId},
                   review_comment = #{reviewComment},
                   reviewed_at = #{reviewedAt},
                   updated_at = NOW(3)
             WHERE id = #{id}
               AND status = 'PENDING'
               AND deleted = 0
            """)
    int transitionFromPending(
            @Param("id") Long id,
            @Param("targetStatus") String targetStatus,
            @Param("reviewerUserId") Long reviewerUserId,
            @Param("reviewComment") String reviewComment,
            @Param("reviewedAt") LocalDateTime reviewedAt
    );
}
