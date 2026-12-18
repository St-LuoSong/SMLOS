package com.smlos.core.controller;

import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.SourcePreviewService;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

@RestController
public class SourcePreviewController {
    private static final String CALLBACK = "/internal/v1/callbacks/previews/{fileId}/{attempt}";
    private final SourcePreviewService previews;

    public SourcePreviewController(SourcePreviewService previews) {
        this.previews = previews;
    }

    @GetMapping("/api/v1/knowledge-bases/{kbId}/files/{fileId}/preview")
    public ResponseEntity<InputStreamResource> preview(
            @PathVariable Long kbId,
            @PathVariable Long fileId,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch
    ) {
        var result = previews.openRange(
                SecurityContextHelper.requireCurrentUser(),
                kbId,
                fileId,
                rangeHeader,
                ifNoneMatch
        );
        if (result.isEmpty()) {
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.RETRY_AFTER, "3").build();
        }
        var preview = result.get();
        CacheControl privateCache = CacheControl.maxAge(5, TimeUnit.MINUTES).cachePrivate().mustRevalidate();

        if (preview.status() == 304) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .cacheControl(privateCache)
                    .eTag(preview.etag())
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .build();
        }
        if (preview.status() == 416) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + preview.totalLength())
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .build();
        }

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(preview.status())
                .cacheControl(privateCache)
                .eTag(preview.etag())
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, "Accept-Ranges, Content-Range, Content-Length, ETag")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(preview.mediaType()));

        if (preview.status() == 206) {
            builder.header(
                    HttpHeaders.CONTENT_RANGE,
                    "bytes " + preview.rangeStart() + "-" + preview.rangeEnd() + "/" + preview.totalLength()
            );
        }
        if (preview.contentLength() >= 0) {
            builder.contentLength(preview.contentLength());
        }
        return builder.body(new InputStreamResource(preview.stream()));
    }

    @PostMapping(CALLBACK + "/claim")
    public ResponseEntity<SourcePreviewService.Conversion> claim(@PathVariable Long fileId,
                                                                @PathVariable UUID attempt) {
        return previews.claim(fileId, attempt).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping(CALLBACK + "/finish")
    public ResponseEntity<Void> finish(@PathVariable Long fileId, @PathVariable UUID attempt,
                                       @RequestParam boolean success) {
        return previews.finish(fileId, attempt, success)
                ? ResponseEntity.noContent().build() : ResponseEntity.status(409).build();
    }
}
