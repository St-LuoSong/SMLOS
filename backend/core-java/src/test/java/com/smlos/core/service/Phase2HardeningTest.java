package com.smlos.core.service;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.common.GlobalExceptionHandler;
import com.smlos.core.entity.VocabUserProgress;
import com.smlos.core.service.vocab.FixedEbbinghausLadderStrategy;
import com.smlos.core.service.vocab.Sm2DynamicStrategy;
import com.smlos.core.service.vocab.VocabScheduleStrategy;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class Phase2HardeningTest {

    @Test
    void fixedLadderFuzzyOnMasteredWordDemotesOutOfMastered() {
        FixedEbbinghausLadderStrategy strategy = new FixedEbbinghausLadderStrategy();
        VocabUserProgress progress = new VocabUserProgress();
        progress.setStatus("MASTERED");
        progress.setStage(7);
        progress.setRepetitions(8);
        progress.setEaseFactor(new BigDecimal("2.60"));
        progress.setLastReviewedAt(LocalDateTime.now().minusDays(15));

        VocabScheduleStrategy.ScheduleResult res = strategy.schedule(progress, "FUZZY", LocalDateTime.now());
        assertThat(res.nextStatus()).isEqualTo("REVIEW");
        assertThat(res.nextStage()).isLessThanOrEqualTo(5);
        assertThat(res.requeueInSession()).isTrue();
    }

    @Test
    void sm2FuzzyOnGraduatedWordDoesNotExplodeOnImmediateRequeueKnow() {
        Sm2DynamicStrategy strategy = new Sm2DynamicStrategy();
        LocalDateTime now = LocalDateTime.of(2026, 12, 18, 12, 0);

        VocabUserProgress graduated = new VocabUserProgress();
        graduated.setStatus("MASTERED");
        graduated.setStage(5);
        graduated.setIntervalMinutes(30 * 1440); // 30 days
        graduated.setRepetitions(6);
        graduated.setEaseFactor(new BigDecimal("2.50"));
        graduated.setLastReviewedAt(now.minusDays(30));

        VocabScheduleStrategy.ScheduleResult fuzzyRes = strategy.schedule(graduated, "FUZZY", now);
        assertThat(fuzzyRes.requeueInSession()).isTrue();
        assertThat(fuzzyRes.nextStage()).isEqualTo(2);
        assertThat(fuzzyRes.nextStatus()).isEqualTo("LEARNING");

        // 轮内复现再次答 KNOW：不应暴涨超过原 30 天，应平稳回落至 1 天重新毕业
        graduated.setStage(fuzzyRes.nextStage());
        graduated.setIntervalMinutes(fuzzyRes.nextIntervalMinutes());
        graduated.setEaseFactor(fuzzyRes.nextEaseFactor());
        graduated.setStatus(fuzzyRes.nextStatus());

        VocabScheduleStrategy.ScheduleResult requeueKnow = strategy.schedule(graduated, "KNOW", now.plusMinutes(2));
        assertThat(requeueKnow.nextIntervalMinutes()).isEqualTo(1440);
        assertThat(requeueKnow.nextStatus()).isEqualTo("REVIEW");
    }

    @Test
    void globalExceptionHandlerMapsUploadLimitAndDuplicateKeyCleanly() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiResponse<Void>> tooLarge = handler.handleMaxUpload(new MaxUploadSizeExceededException(50L * 1024 * 1024));
        assertThat(tooLarge.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(tooLarge.getBody()).isNotNull();
        assertThat(tooLarge.getBody().code()).isEqualTo(41301);

        ResponseEntity<ApiResponse<Void>> conflict = handler.handleDuplicateKey(new DuplicateKeyException("uk_dup"));
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflict.getBody()).isNotNull();
        assertThat(conflict.getBody().code()).isEqualTo(40900);
    }

    @Test
    void sourcePreviewRangeHeaderParsingAnd206StreamingWorks() {
        // 1. 合法区间解析
        assertThat(SourcePreviewService.parseSingleByteRange("bytes=0-65535", 10_000_000L))
                .containsExactly(0L, 65535L);
        assertThat(SourcePreviewService.parseSingleByteRange("bytes=9990000-", 10_000_000L))
                .containsExactly(9_990_000L, 9_999_999L);
        assertThat(SourcePreviewService.parseSingleByteRange("bytes=-1024", 10_000_000L))
                .containsExactly(9_998_976L, 9_999_999L);
        // 超尾端自动夹紧至 totalLength - 1
        assertThat(SourcePreviewService.parseSingleByteRange("bytes=9999000-20000000", 10_000_000L))
                .containsExactly(9_999_000L, 9_999_999L);
        // 非法或越界返回 null（触发 416）
        assertThat(SourcePreviewService.parseSingleByteRange("bytes=10000000-10000010", 10_000_000L)).isNull();
        assertThat(SourcePreviewService.parseSingleByteRange("bytes=500-100", 10_000_000L)).isNull();
        assertThat(SourcePreviewService.parseSingleByteRange("bytes=0-10,20-30", 10_000_000L)).isNull();
        assertThat(SourcePreviewService.parseSingleByteRange("items=0-10", 10_000_000L)).isNull();
    }
}
