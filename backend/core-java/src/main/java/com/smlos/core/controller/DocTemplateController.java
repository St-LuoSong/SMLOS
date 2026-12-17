package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.DocTemplateDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.DocTemplateService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/doc-templates")
public class DocTemplateController {

    private final DocTemplateService docTemplateService;

    public DocTemplateController(DocTemplateService docTemplateService) {
        this.docTemplateService = docTemplateService;
    }

    @GetMapping
    public ApiResponse<List<DocTemplateDtos.DocTemplateItemDto>> listTemplates(
            @RequestParam(defaultValue = "ALL") String docFormat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String keyword
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(docTemplateService.listTemplates(currentUser, docFormat, category, keyword));
    }

    @GetMapping("/{templateId}")
    public ApiResponse<DocTemplateDtos.DocTemplateDetailDto> getTemplate(@PathVariable Long templateId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(docTemplateService.getTemplateDetail(currentUser, templateId));
    }

    @PostMapping
    public ApiResponse<DocTemplateDtos.DocTemplateDetailDto> createUserTemplate(
            @Valid @RequestBody DocTemplateDtos.CreateUserTemplateRequest request
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(docTemplateService.createUserTemplate(currentUser, request));
    }

    @DeleteMapping("/{templateId}")
    public ApiResponse<Void> deleteUserTemplate(@PathVariable Long templateId) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        docTemplateService.deleteUserTemplate(currentUser, templateId);
        return ApiResponse.ok(null);
    }
}
