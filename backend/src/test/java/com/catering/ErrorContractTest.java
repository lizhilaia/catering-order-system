package com.catering;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 状态码契约测试：HTTP 状态与 body 的 code 双写一致。
 * 覆盖 401 未登录、403 跨店、400 业务拒绝、404 路径不存在、500 未捕获异常。
 */
@SpringBootTest
@AutoConfigureMockMvc
@org.springframework.test.context.ActiveProfiles("test")
@Import(ErrorContractTest.BoomController.class)
class ErrorContractTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @RestController
    static class BoomController {
        @GetMapping("/api/__test/boom")
        public String boom() {
            throw new IllegalStateException("deliberate");
        }
    }

    @Test
    @DisplayName("无令牌访问受保护接口返回 HTTP 401 + code 401")
    void unauthorized() throws Exception {
        var response = mockMvc.perform(get("/api/auth/me")).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(body(response.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(401);
        assertThat(body(response.getContentAsString(StandardCharsets.UTF_8)).get("data").isNull()).isTrue();
    }

    @Test
    @DisplayName("登录接口为公共入口，无令牌可访问")
    void loginIsPublic() throws Exception {
        var response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"Admin@123\"}"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(body(response.getContentAsString(StandardCharsets.UTF_8)).get("data").get("token").asText())
                .isNotBlank();
    }

    @Test
    @DisplayName("错误口令返回 HTTP 400 + code 4005")
    void loginFailed() throws Exception {
        var response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"wrong-password\"}"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(body(response.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4005);
    }

    @Test
    @DisplayName("店长跨店访问返回 HTTP 403 + code 403 且无数据")
    void crossStoreForbidden() throws Exception {
        String token = login("manager01", "Store@123");
        var response = mockMvc.perform(get("/api/admin/stores/3").header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(403);
        JsonNode body = body(response.getContentAsString(StandardCharsets.UTF_8));
        assertThat(body.get("code").asInt()).isEqualTo(403);
        assertThat(body.get("data").isNull()).isTrue();
    }

    @Test
    @DisplayName("me 返回清单内的权限点与令牌到期时间，且不含密码")
    void meReturnsPermissionCatalogAndExpiry() throws Exception {
        String token = login("manager01", "Store@123");
        var response = mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode data = body(response.getContentAsString(StandardCharsets.UTF_8)).get("data");
        assertThat(data.has("password")).isFalse();
        assertThat(data.get("expiresAt").asLong()).isGreaterThan(System.currentTimeMillis());
        java.util.List<String> perms = objectMapper.convertValue(
                data.get("permissions"), objectMapper.getTypeFactory()
                        .constructCollectionType(java.util.List.class, String.class));
        assertThat(perms).contains("kds:view").contains("store:view").doesNotContain("store:manage").doesNotContain("admin:*");
    }

    @Test
    @DisplayName("不存在的路径返回 HTTP 404 + code 404（带令牌时，不被改成 401）")
    void notFound() throws Exception {
        var response = mockMvc.perform(get("/api/not-exist").header("Authorization", "Bearer " + login()))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(body(response.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(404);
    }

    @Test
    @DisplayName("默认拒绝：无令牌访问从未登记的 /api 路径返回 HTTP 401 + code 401，不是 404")
    void unregisteredPathIsRejected() throws Exception {
        var response = mockMvc.perform(get("/api/unknown/probe")).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(401);
        JsonNode body = body(response.getContentAsString(StandardCharsets.UTF_8));
        assertThat(body.get("code").asInt()).isEqualTo(401);
        assertThat(body.get("data").isNull()).isTrue();
    }

    @Test
    @DisplayName("公开探针：无令牌访问 /api/health 返回 HTTP 200 + code 0，且仅含 status")
    void healthIsPublicAndMinimal() throws Exception {
        var response = mockMvc.perform(get("/api/health")).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode body = body(response.getContentAsString(StandardCharsets.UTF_8));
        assertThat(body.get("code").asInt()).isEqualTo(0);
        assertThat(body.get("data").get("status").asText()).isEqualTo("up");
        assertThat(body.get("data").size()).isEqualTo(1);
    }

    @Test
    @DisplayName("未捕获异常返回 HTTP 500 + code 5000（已登录，越过了默认拒绝闸门）")
    void uncaughtException() throws Exception {
        var response = mockMvc.perform(get("/api/__test/boom").header("Authorization", "Bearer " + login()))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(body(response.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(5000);
    }

    private String login() throws Exception {
        return login("admin", "Admin@123");
    }

    private String login(String username, String password) throws Exception {
        String payload = objectMapper.writeValueAsString(java.util.Map.of("username", username, "password", password));
        String content = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return body(content).get("data").get("token").asText();
    }

    private JsonNode body(String json) throws Exception {
        return objectMapper.readTree(json);
    }
}