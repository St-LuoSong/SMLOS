package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.KnowledgeBaseDtos;
import com.smlos.core.dto.KnowledgeDocumentDtos;
import com.smlos.core.dto.KnowledgeExportDtos;
import com.smlos.core.dto.KnowledgeNodeDtos;
import com.smlos.core.dto.TaskDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.KnowledgeBaseService;
import com.smlos.core.service.KnowledgeDocumentService;
import com.smlos.core.service.KnowledgeExportService;
import com.smlos.core.service.KnowledgeNodeService;
import jakarta.validation.Valid;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import java.util.concurrent.TimeUnit;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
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
    private final KnowledgeDocumentService knowledgeDocumentService;
    private final KnowledgeExportService knowledgeExportService;

    public KnowledgeBaseController(
            KnowledgeBaseService knowledgeBaseService,
            KnowledgeNodeService knowledgeNodeService,
            KnowledgeDocumentService knowledgeDocumentService,
            KnowledgeExportService knowledgeExportService
    ) {
        this.knowledgeBaseService = knowledgeBaseService;
        this.knowledgeNodeService = knowledgeNodeService;
        this.knowledgeDocumentService = knowledgeDocumentService;
        this.knowledgeExportService = knowledgeExportService;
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
            @PathVariable Long fileId,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        KnowledgeBaseService.DownloadedSourceFile downloaded =
                knowledgeBaseService.openSourceFileForDownload(currentUser, kbId, fileId, ifNoneMatch);

        CacheControl privateCache = CacheControl.maxAge(5, TimeUnit.MINUTES).cachePrivate().mustRevalidate();
        if (downloaded.notModified()) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.NOT_MODIFIED)
                    .cacheControl(privateCache)
                    .eTag(downloaded.etag())
                    .build();
        }

        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(downloaded.filename(), StandardCharsets.UTF_8)
                .build();

        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(downloaded.mimeType());
        } catch (Exception ignored) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .cacheControl(privateCache)
                .eTag(downloaded.etag())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(mediaType);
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
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "true") boolean includeContent
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeBaseService.listKnowledgeBaseNodes(currentUser, kbId, keyword, includeContent));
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

    @GetMapping("/{kbId}/nodes/{nodeId}/document")
    public ApiResponse<KnowledgeDocumentDtos.NodeDocumentResponse> getNodeDocument(
            @PathVariable Long kbId,
            @PathVariable Long nodeId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeDocumentService.getNodeDocument(currentUser, kbId, nodeId));
    }

    @PutMapping("/{kbId}/nodes/{nodeId}/document")
    public ApiResponse<KnowledgeDocumentDtos.NodeDocumentResponse> saveNodeDocument(
            @PathVariable Long kbId,
            @PathVariable Long nodeId,
            @Valid @RequestBody KnowledgeDocumentDtos.SaveNodeDocumentRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeDocumentService.saveNodeDocument(currentUser, kbId, nodeId, request));
    }

    @PostMapping("/{kbId}/nodes/{nodeId}/editing-heartbeat")
    public ApiResponse<List<KnowledgeDocumentDtos.ActiveEditorDto>> editingHeartbeat(
            @PathVariable Long kbId,
            @PathVariable Long nodeId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeDocumentService.heartbeatEditing(currentUser, kbId, nodeId));
    }

    @DeleteMapping("/{kbId}/nodes/{nodeId}/editing-heartbeat")
    public ApiResponse<Map<String, Object>> leaveEditing(
            @PathVariable Long kbId,
            @PathVariable Long nodeId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        knowledgeDocumentService.leaveEditing(currentUser, kbId, nodeId);
        return ApiResponse.ok(Map.of("released", true));
    }

    @GetMapping("/{kbId}/nodes/{nodeId}/versions")
    public ApiResponse<List<KnowledgeDocumentDtos.NodeVersionItemDto>> listNodeVersions(
            @PathVariable Long kbId,
            @PathVariable Long nodeId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeDocumentService.listNodeVersions(currentUser, kbId, nodeId));
    }

    @PostMapping("/{kbId}/nodes/{nodeId}/versions/{versionId}/restore")
    public ApiResponse<KnowledgeDocumentDtos.NodeDocumentResponse> restoreNodeVersion(
            @PathVariable Long kbId,
            @PathVariable Long nodeId,
            @PathVariable Long versionId,
            @RequestBody(required = false) KnowledgeDocumentDtos.RestoreVersionRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeDocumentService.restoreNodeVersion(currentUser, kbId, nodeId, versionId, request));
    }

    @PostMapping(value = "/{kbId}/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<KnowledgeDocumentDtos.KbImageUploadResponse> uploadKbImage(
            @PathVariable Long kbId,
            @RequestParam("file") MultipartFile file
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeDocumentService.uploadKbImage(currentUser, kbId, file));
    }

    @GetMapping("/{kbId}/images/{imageId}")
    public ResponseEntity<InputStreamResource> getKbImage(
            @PathVariable Long kbId,
            @PathVariable String imageId
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        KnowledgeDocumentService.DownloadedKbImage image =
                knowledgeDocumentService.openKbImage(currentUser, kbId, imageId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache().cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(image.mimeType()))
                .body(new InputStreamResource(image.stream()));
    }

    @GetMapping("/{kbId}/assets/{fileId}/{assetName}")
    public ResponseEntity<InputStreamResource> getParsedAsset(
            @PathVariable Long kbId,
            @PathVariable Long fileId,
            @PathVariable String assetName
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        KnowledgeDocumentService.DownloadedKbImage asset =
                knowledgeDocumentService.openParsedAsset(currentUser, kbId, fileId, assetName);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(1, TimeUnit.HOURS).cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(asset.mimeType()))
                .body(new InputStreamResource(asset.stream()));
    }

    @PostMapping("/{kbId}/export/pptx-outline")
    public ApiResponse<KnowledgeExportDtos.PptxOutlineResponse> previewPptxOutline(
            @PathVariable Long kbId,
            @Valid @RequestBody(required = false) KnowledgeExportDtos.PptxOutlineRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeExportService.previewPptxOutline(currentUser, kbId, request));
    }

    @PostMapping("/{kbId}/export")
    public ApiResponse<TaskDtos.TaskResponse> createExportTask(
            @PathVariable Long kbId,
            @Valid @RequestBody(required = false) KnowledgeExportDtos.CreateExportRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(knowledgeExportService.createExportTask(currentUser, kbId, request));
    }
}
