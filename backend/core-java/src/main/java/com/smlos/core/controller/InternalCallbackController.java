package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/internal/v1/callbacks")
public class InternalCallbackController {

    @PostMapping("/ping")
    public ApiResponse<Map<String, String>> ping() {
        return ApiResponse.ok(Map.of("status", "accepted", "receiver", "smlos-core-java"));
    }
}
