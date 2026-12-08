package com.smlos.core.controller;

import com.smlos.core.common.ApiResponse;
import com.smlos.core.dto.TaskDtos;
import com.smlos.core.service.AsyncTaskService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/internal/v1/callbacks")
public class InternalCallbackController {

    private final ObjectProvider<AsyncTaskService> asyncTaskServiceProvider;

    public InternalCallbackController(ObjectProvider<AsyncTaskService> asyncTaskServiceProvider) {
        this.asyncTaskServiceProvider = asyncTaskServiceProvider;
    }

    @PostMapping("/ping")
    public ApiResponse<Map<String, String>> ping() {
        return ApiResponse.ok(Map.of("status", "accepted", "receiver", "smlos-core-java"));
    }

    @PostMapping("/tasks/{taskUuid}")
    public ApiResponse<Map<String, Object>> taskCallback(
            @PathVariable String taskUuid,
            @RequestBody TaskDtos.TaskCallbackRequest request
    ) {
        AsyncTaskService service = asyncTaskServiceProvider.getIfAvailable();
        if (service == null) {
            return ApiResponse.ok(Map.of("status", "noop", "taskUuid", taskUuid));
        }
        return ApiResponse.ok(service.handleTaskCallback(taskUuid, request));
    }
}
