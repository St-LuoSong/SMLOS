package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.KnowledgeBaseDtos;
import com.smlos.core.dto.KnowledgeNodeDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.KnowledgeBaseService;
import com.smlos.core.service.KnowledgeNodeService;
import jakarta.validation.Valid;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/knowledge-bases")
public class KnowledgeBaseController {

    private final KnowledgeBaseService knowledgeBaseService;
    private final KnowledgeNodeService knowledgeNodeService;

    public KnowledgeBaseController(
            KnowledgeBaseService knowledgeBaseService,
            KnowledgeNodeService knowledgeNodeService
    ) {
        this.knowledgeBaseService = knowledgeBaseService;
        this.knowledgeNodeService = knowledgeNodeService;
    }

    @GetMapping
    public ApiResponse<List<KnowledgeBaseDtos.KbResponse>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "active") String archived,
            @RequestParam(defaultValue = "lastModifiedAt") String sortBy
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeBaseService.listKnowledgeBases(currentUser, keyword, category, archived, sortBy));
    }

    @PostMapping
    public ApiResponse<KnowledgeBaseDtos.KbResponse> create(
            @Valid @RequestBody KnowledgeBaseDtos.CreateKbRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeBaseService.createKnowledgeBase(currentUser, request));
    }

    @GetMapping("/{kbId}")
    public ApiResponse<KnowledgeBaseDtos.KbResponse> detail(@PathVariable Long kbId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeBaseService.getKnowledgeBase(currentUser, kbId));
    }

    @PutMapping("/{kbId}")
    public ApiResponse<KnowledgeBaseDtos.KbResponse> update(
            @PathVariable Long kbId,
            @Valid @RequestBody KnowledgeBaseDtos.UpdateKbRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeBaseService.updateKnowledgeBase(currentUser, kbId, request));
    }

    @PatchMapping("/{kbId}/archive")
    public ApiResponse<KnowledgeBaseDtos.KbResponse> toggleArchive(@PathVariable Long kbId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeBaseService.toggleArchive(currentUser, kbId));
    }

    @DeleteMapping("/{kbId}")
    public ApiResponse<Map<String, Object>> delete(@PathVariable Long kbId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        knowledgeBaseService.deleteKnowledgeBase(currentUser, kbId);
        return ApiResponse.ok(Map.of("deleted", true, "id", String.valueOf(kbId)));
    }

    @GetMapping("/{kbId}/files")
    public ApiResponse<List<KnowledgeBaseDtos.KbSourceFileResponse>> listFiles(@PathVariable Long kbId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeBaseService.listSourceFiles(currentUser, kbId));
    }

    @PostMapping(value = "/{kbId}/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<KnowledgeBaseDtos.BatchUploadResponse> uploadFiles(
            @PathVariable Long kbId,
            @RequestParam("files") MultipartFile[] files,
            @RequestParam(defaultValue = "true") boolean autoStage2
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeBaseService.uploadSourceFiles(currentUser, kbId, files, autoStage2));
    }

    @GetMapping("/{kbId}/files/{fileId}/download")
    public ResponseEntity<InputStreamResource> downloadFile(
            @PathVariable Long kbId,
            @PathVariable Long fileId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        KnowledgeBaseService.DownloadedSourceFile downloaded =
                knowledgeBaseService.openSourceFileForDownload(currentUser, kbId, fileId);

        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(downloaded.filename(), StandardCharsets.UTF_8)
                .build();

        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.parseMediaType(downloaded.mimeType()));
        if (downloaded.contentLength() >= 0) {
            builder.contentLength(downloaded.contentLength());
        }
        return builder.body(new InputStreamResource(downloaded.stream()));
    }

    @DeleteMapping("/{kbId}/files/{fileId}")
    public ApiResponse<KnowledgeBaseDtos.FileDeleteResult> deleteFile(
            @PathVariable Long kbId,
            @PathVariable Long fileId,
            @RequestParam(defaultValue = "false") boolean deleteUneditedNodes
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeBaseService.deleteSourceFile(currentUser, kbId, fileId, deleteUneditedNodes));
    }

    @GetMapping("/{kbId}/files/{fileId}/chunks")
    public ApiResponse<KnowledgeBaseDtos.FileChunksResponse> listFileChunks(
            @PathVariable Long kbId,
            @PathVariable Long fileId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeBaseService.listSourceFileChunks(currentUser, kbId, fileId));
    }

    @GetMapping("/{kbId}/nodes")
    public ApiResponse<KnowledgeBaseDtos.KbOutlineResponse> listNodes(
            @PathVariable Long kbId,
            @RequestParam(required = false) String keyword
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeBaseService.listKnowledgeBaseNodes(currentUser, kbId, keyword));
    }

    @GetMapping("/{kbId}/nodes/{nodeId}")
    public ApiResponse<KnowledgeBaseDtos.KbNodeResponse> getNode(
            @PathVariable Long kbId,
            @PathVariable Long nodeId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeBaseService.getKnowledgeBaseNode(currentUser, kbId, nodeId));
    }

    @PostMapping("/{kbId}/nodes")
    public ApiResponse<KnowledgeBaseDtos.KbNodeResponse> createNode(
            @PathVariable Long kbId,
            @Valid @RequestBody KnowledgeNodeDtos.CreateNodeRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeNodeService.createNode(currentUser, kbId, request));
    }

    @PatchMapping("/{kbId}/nodes/{nodeId}")
    public ApiResponse<KnowledgeBaseDtos.KbNodeResponse> updateNode(
            @PathVariable Long kbId,
            @PathVariable Long nodeId,
            @Valid @RequestBody KnowledgeNodeDtos.UpdateNodeRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeNodeService.updateNode(currentUser, kbId, nodeId, request));
    }

    @PostMapping("/{kbId}/nodes/reorder")
    public ApiResponse<KnowledgeBaseDtos.KbOutlineResponse> reorderNode(
            @PathVariable Long kbId,
            @Valid @RequestBody KnowledgeNodeDtos.ReorderNodeRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeNodeService.reorderNode(currentUser, kbId, request));
    }

    @PostMapping("/{kbId}/nodes/merge")
    public ApiResponse<KnowledgeBaseDtos.KbNodeResponse> mergeNodes(
            @PathVariable Long kbId,
            @Valid @RequestBody KnowledgeNodeDtos.MergeNodesRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeNodeService.mergeNodes(currentUser, kbId, request));
    }

    @PostMapping("/{kbId}/nodes/{nodeId}/split")
    public ApiResponse<List<KnowledgeBaseDtos.KbNodeResponse>> splitNode(
            @PathVariable Long kbId,
            @PathVariable Long nodeId,
            @RequestBody(required = false) KnowledgeNodeDtos.SplitNodeRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeNodeService.splitNode(currentUser, kbId, nodeId, request));
    }

    @DeleteMapping("/{kbId}/nodes/{nodeId}")
    public ApiResponse<KnowledgeNodeDtos.DeleteNodeResult> deleteNode(
            @PathVariable Long kbId,
            @PathVariable Long nodeId,
            @RequestParam(defaultValue = "true") boolean cascadeChildren
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeNodeService.deleteNode(currentUser, kbId, nodeId, cascadeChildren));
    }

    @PostMapping("/{kbId}/nodes/{nodeId}/reorganize")
    public ApiResponse<KnowledgeNodeDtos.ReorganizeNodeResponse> reorganizeNode(
            @PathVariable Long kbId,
            @PathVariable Long nodeId,
            @RequestBody(required = false) KnowledgeNodeDtos.ReorganizeNodeRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeNodeService.reorganizeNode(currentUser, kbId, nodeId, request));
    }
}
