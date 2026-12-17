package com.smlos.core.dto;

import jakarta.validation.constraints.Size;

import java.util.List;

public final class KnowledgeExportDtos {

    private KnowledgeExportDtos() {
    }

    public record ExportOptionsDto(
            String template,
            String paperSize,
            String orientation,
            String marginPreset,
            String fontFamily,
            Integer fontSizePt,
            Boolean includeToc,
            Boolean includeHeaderFooter,
            Boolean includePageNumbers,
            Boolean includeSourceAnchors,
            String headerText
    ) {}

    public record PptxSlideOutlineDto(
            Integer slideNo,
            String title,
            String subtitle,
            List<String> bullets,
            String formula,
            String imageUrl,
            String speakerNotes,
            String layout,
            String leftTitle,
            List<String> leftBullets,
            String rightTitle,
            List<String> rightBullets
    ) {
        public PptxSlideOutlineDto(
                Integer slideNo,
                String title,
                String subtitle,
                List<String> bullets,
                String formula,
                String imageUrl,
                String speakerNotes
        ) {
            this(slideNo, title, subtitle, bullets, formula, imageUrl, speakerNotes, null, null, null, null, null);
        }
    }

    public record PptxOutlineRequest(
            @Size(max = 240, message = "演示标题不能超过 240 字")
            String title,
            List<Long> nodeIds,
            String mode,
            String customInstruction,
            Long providerId
    ) {}

    public record PptxOutlineResponse(
            String mode,
            String title,
            List<PptxSlideOutlineDto> slides
    ) {}

    public record CreateExportRequest(
            @Size(max = 240, message = "导出标题不能超过 240 字")
            String title,
            String format,
            List<Long> nodeIds,
            ExportOptionsDto options,
            List<PptxSlideOutlineDto> customSlides
    ) {}
}
