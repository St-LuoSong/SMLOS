package com.smlos.core.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smlos.core.entity.KbSourceFile;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface KbSourceFileMapper extends BaseMapper<KbSourceFile> {

    String ACTIVE_FAILURE_COOLDOWN = "preview_changed_at > UTC_TIMESTAMP(3) - INTERVAL 5 MINUTE";

    // The same database clock writes timestamps and decides whether a lease is stale.
    @Update("""
            UPDATE kb_source_file
            SET preview_status = 'QUEUED', preview_attempt = #{attempt},
                preview_changed_at = UTC_TIMESTAMP(3), updated_at = updated_at
            WHERE id = #{file.id} AND kb_id = #{file.kbId} AND deleted = 0
              AND preview_status = #{file.previewStatus}
              AND preview_attempt <=> #{file.previewAttempt}
              AND NOT COALESCE(CASE preview_status
                   WHEN 'QUEUED' THEN preview_changed_at > UTC_TIMESTAMP(3) - INTERVAL 30 MINUTE
                   WHEN 'RUNNING' THEN preview_changed_at > UTC_TIMESTAMP(3) - INTERVAL 3 MINUTE
                   WHEN 'FAILED' THEN
            """ + ACTIVE_FAILURE_COOLDOWN + """

                   ELSE FALSE
                 END, FALSE)
            """)
    int enqueuePreview(@Param("file") KbSourceFile file, @Param("attempt") String attempt);

    @Select("SELECT EXISTS (SELECT 1 FROM kb_source_file WHERE id = #{id} AND deleted = 0 "
            + "AND preview_status = 'FAILED' AND " + ACTIVE_FAILURE_COOLDOWN + ")")
    boolean isPreviewFailureCoolingDown(@Param("id") Long fileId);

    @Update("""
            UPDATE kb_source_file
            SET preview_status = #{next}, preview_changed_at = UTC_TIMESTAMP(3), updated_at = updated_at
            WHERE id = #{id} AND deleted = 0 AND preview_attempt = #{attempt} AND preview_status = #{expected}
            """)
    int transitionPreview(@Param("id") Long fileId, @Param("attempt") String attempt,
                          @Param("expected") String expected, @Param("next") String next);
}
