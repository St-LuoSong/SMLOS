package com.smlos.core.controller;

import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.SourcePreviewService;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
public class SourcePreviewController {
    private static final String CALLBACK = "/internal/v1/callbacks/previews/{fileId}/{attempt}";
    private final SourcePreviewService previews;

    public SourcePreviewController(SourcePreviewService previews) {
        this.previews = previews;
    }

    @GetMapping("/api/v1/knowledge-bases/{kbId}/files/{fileId}/preview")
    public ResponseEntity<InputStreamResource> preview(@PathVariable Long kbId, @PathVariable Long fileId) {
        var result = previews.open(SecurityContextHelper.requireCurrentUser(), kbId, fileId);
        if (result.isEmpty()) {
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.RETRY_AFTER, "3").build();
        }
        var preview = result.get();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(preview.mediaType()))
                .body(new InputStreamResource(preview.stream()));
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
