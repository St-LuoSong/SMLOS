package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.DashboardDtos;
import com.smlos.core.security.AuthenticatedUser;
import com.smlos.core.security.SecurityContextHelper;
import com.smlos.core.service.LearningDiagnosisService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/dashboard")
public class DashboardController {

    private final LearningDiagnosisService learningDiagnosisService;

    public DashboardController(LearningDiagnosisService learningDiagnosisService) {
        this.learningDiagnosisService = learningDiagnosisService;
    }

    @GetMapping("/diagnosis")
    public ApiResponse<DashboardDtos.LearningDiagnosisResponse> getDiagnosis(
            @RequestParam(defaultValue = "30") int days
    ) {
        AuthenticatedUser currentUser = SecurityContextHelper.requireCurrentUser();
        return ApiResponse.ok(learningDiagnosisService.getLearningDiagnosis(currentUser, days));
    }
}
