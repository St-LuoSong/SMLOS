package com.smlos.core;

import com.smlos.core.config.InternalTokenFilter;
import com.smlos.core.config.SecurityConfig;
import com.smlos.core.config.SmlosProperties;
import com.smlos.core.controller.HealthController;
import com.smlos.core.controller.InternalCallbackController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {HealthController.class, InternalCallbackController.class})
@Import({SecurityConfig.class, HealthControllerTest.TestPropsConfig.class})
@TestPropertySource(properties = {
        "smlos.brand.name=SMLOS 智学助手",
        "smlos.cors.allowed-origins=http://localhost:5173",
        "smlos.ai-python.base-url=http://127.0.0.1:18000",
        "smlos.ai-python.internal-token=test-internal-token",
        "smlos.litellm.base-url=http://127.0.0.1:14000",
        "smlos.litellm.master-key=test-key",
        "smlos.minio.endpoint=http://127.0.0.1:19000",
        "smlos.minio.access-key=test",
        "smlos.minio.secret-key=test",
        "smlos.minio.bucket-raw=raw",
        "smlos.minio.bucket-exports=exports",
        "smlos.minio.bucket-temp=temp"
})
class HealthControllerTest {

    @EnableConfigurationProperties(SmlosProperties.class)
    static class TestPropsConfig {}

    @Autowired
    private MockMvc mockMvc;

    @Test
    void systemMetaEndpointIsPublicAndReturnsBrand() throws Exception {
        mockMvc.perform(get("/api/v1/system/meta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.brandName").value("SMLOS 智学助手"))
                .andExpect(jsonPath("$.data.defaultTheme").value("system"));
    }

    @Test
    void healthEndpointIsPublicAndIncludesMinioProbe() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.service").value("smlos-core-java"))
                .andExpect(jsonPath("$.data.dependencies.minio").exists());
    }

    @Test
    void internalCallbackRejectsMissingOrWrongToken() throws Exception {
        mockMvc.perform(post("/internal/v1/callbacks/ping"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        mockMvc.perform(post("/internal/v1/callbacks/ping")
                        .header(InternalTokenFilter.HEADER_NAME, "wrong-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    @Test
    void internalCallbackAcceptsValidToken() throws Exception {
        mockMvc.perform(post("/internal/v1/callbacks/ping")
                        .header(InternalTokenFilter.HEADER_NAME, "test-internal-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("accepted"));
    }
}
