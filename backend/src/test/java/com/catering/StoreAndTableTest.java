package com.catering;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * I-03 门店与桌台契约测试：按角色拆分列表范围、仅总部可写、桌台状态只由业务写、二维码签名。
 */
@SpringBootTest
@AutoConfigureMockMvc
@org.springframework.test.context.ActiveProfiles("test")
class StoreAndTableTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 本类造的门店/桌台，以及被改过 area 的既有桌台（id → 原值），@AfterEach 按 id 精确恢复或删除。 */
    private final List<Long> createdStoreIds = new ArrayList<>();
    private final List<Long> createdTableIds = new ArrayList<>();
    private final Map<Long, String> tableAreaRestore = new LinkedHashMap<>();

    @AfterEach
    void tearDown() {
        for (Map.Entry<Long, String> entry : tableAreaRestore.entrySet()) {
            jdbcTemplate.update("UPDATE dining_table SET area = ? WHERE id = ?", entry.getValue(), entry.getKey());
        }
        tableAreaRestore.clear();
        for (Long tableId : createdTableIds) {
            jdbcTemplate.update("DELETE FROM dining_table WHERE id = ?", tableId);
        }
        createdTableIds.clear();
        for (Long storeId : createdStoreIds) {
            jdbcTemplate.update("DELETE FROM dining_table WHERE store_id = ?", storeId);
            jdbcTemplate.update("DELETE FROM store WHERE id = ?", storeId);
        }
        createdStoreIds.clear();
    }

    @Test
    @DisplayName("总部门店列表返回全部门店，total 为全量")
    void hqSeesAllStores() throws Exception {
        JsonNode data = body(get("/api/admin/stores?pageNum=1&pageSize=20").header("Authorization", "Bearer " + hqToken())).get("data");
        assertThat(data.get("total").asLong()).isGreaterThanOrEqualTo(2);
        assertThat(data.get("pageNum").asLong()).isEqualTo(1);
        assertThat(data.get("pageSize").asLong()).isEqualTo(20);
        assertThat(data.get("list").isArray()).isTrue();
    }

    @Test
    @DisplayName("店长门店列表只返回本店一条，total 为 1（不泄露门店总数）")
    void managerSeesOnlyOwnStore() throws Exception {
        JsonNode data = body(get("/api/admin/stores").header("Authorization", "Bearer " + managerToken())).get("data");
        assertThat(data.get("total").asLong()).isEqualTo(1);
        assertThat(data.get("list").size()).isEqualTo(1);
        assertThat(data.get("list").get(0).get("storeCode").asText()).isEqualTo("S001");
    }

    @Test
    @DisplayName("店长访问别家门店详情返回 403")
    void managerCannotReadOtherStore() throws Exception {
        var response = mockMvc.perform(MockMvcRequestBuilders.get("/api/admin/stores/3")
                        .header("Authorization", "Bearer " + managerToken()))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(body(response.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(403);
    }

    @Test
    @DisplayName("店长调门店写接口返回 403：权限点 store:manage 最小角色为 HQ_ADMIN，服务端判定")
    void managerCannotWriteStores() throws Exception {
        String token = managerToken();
        String payload = "{\"storeCode\":\"S900\",\"storeName\":\"越权店\"}";

        var create = mockMvc.perform(post("/api/admin/stores")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse();
        assertThat(create.getStatus()).isEqualTo(403);
        assertThat(body(create.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(403);

        var update = mockMvc.perform(put("/api/admin/stores/1")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse();
        assertThat(update.getStatus()).isEqualTo(403);

        var status = mockMvc.perform(patch("/api/admin/stores/1/status")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"businessStatus\":0}"))
                .andReturn().getResponse();
        assertThat(status.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("店长可读本店门店（store:view）：列表与详情均 200")
    void managerCanReadOwnStore() throws Exception {
        String token = managerToken();
        var list = mockMvc.perform(get("/api/admin/stores").header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(list.getStatus()).isEqualTo(200);

        var detail = mockMvc.perform(get("/api/admin/stores/1").header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(detail.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("总部新增门店成功后立刻出现在列表里")
    void hqCreateStoreThenListed() throws Exception {
        String token = hqToken();
        String code = "S9" + (System.currentTimeMillis() % 100000);

        var created = mockMvc.perform(post("/api/admin/stores")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"storeCode\":\"" + code + "\",\"storeName\":\"接口新增店\",\"address\":\"测试地址\",\"phone\":\"0551-1\"}"))
                .andReturn().getResponse();
        assertThat(created.getStatus()).isEqualTo(200);
        JsonNode createdData = body(created.getContentAsString(StandardCharsets.UTF_8)).get("data");
        assertThat(createdData.get("storeCode").asText()).isEqualTo(code);
        assertThat(createdData.get("businessStatus").asInt()).isEqualTo(1);
        createdStoreIds.add(createdData.get("id").asLong());

        JsonNode list = body(get("/api/admin/stores?pageNum=1&pageSize=200").header("Authorization", "Bearer " + token)).get("data").get("list");
        boolean found = false;
        for (JsonNode node : list) {
            if (code.equals(node.get("storeCode").asText())) {
                found = true;
            }
        }
        assertThat(found).isTrue();
    }

    @Test
    @DisplayName("新增桌台状态固定为 0 空闲，并带签名二维码；桌号重复返回 4001")
    void createTableDefaultsIdleAndSigned() throws Exception {
        String token = hqToken();
        String tableNo = "T" + (System.currentTimeMillis() % 10000);

        var created = mockMvc.perform(post("/api/admin/tables?storeId=1")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tableNo\":\"" + tableNo + "\",\"area\":\"大厅\",\"seats\":4}"))
                .andReturn().getResponse();
        assertThat(created.getStatus()).isEqualTo(200);
        JsonNode table = body(created.getContentAsString(StandardCharsets.UTF_8)).get("data");
        createdTableIds.add(table.get("id").asLong());
        assertThat(table.get("status").asInt()).isZero();
        assertThat(table.get("statusLabel").asText()).isEqualTo("空闲");
        assertThat(table.get("statusColor").asText()).isEqualTo("green");
        assertThat(table.get("qrCode").asText()).contains("storeId=1").contains("tableId=").contains("sig=");

        var dup = mockMvc.perform(post("/api/admin/tables?storeId=1")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tableNo\":\"" + tableNo + "\",\"area\":\"大厅\",\"seats\":4}"))
                .andReturn().getResponse();
        assertThat(dup.getStatus()).isEqualTo(400);
        assertThat(body(dup.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4001);
    }

    @Test
    @DisplayName("修改桌台不能改状态：即使请求体带 status 也被忽略")
    void updateTableIgnoresStatus() throws Exception {
        String token = hqToken();
        JsonNode list = body(get("/api/admin/tables?storeId=1&pageSize=200").header("Authorization", "Bearer " + token)).get("data").get("list");
        assertThat(list.size()).isGreaterThan(0);
        long tableId = list.get(0).get("id").asLong();
        String tableNo = list.get(0).get("tableNo").asText();
        // 这个用例改的是既有桌台的 area，结束后要恢复原值（不删演示桌台）
        tableAreaRestore.put(tableId, list.get(0).get("area").asText());

        var response = mockMvc.perform(put("/api/admin/tables/" + tableId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tableNo\":\"" + tableNo + "\",\"area\":\"靠窗\",\"seats\":6,\"status\":3}"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode updated = body(response.getContentAsString(StandardCharsets.UTF_8)).get("data");
        assertThat(updated.get("status").asInt()).isZero();
        assertThat(updated.get("area").asText()).isEqualTo("靠窗");
    }

    @Test
    @DisplayName("店长桌台列表只含本店桌台")
    void managerTableListScopedToOwnStore() throws Exception {
        JsonNode data = body(get("/api/admin/tables?pageSize=200").header("Authorization", "Bearer " + managerToken())).get("data");
        for (JsonNode table : data.get("list")) {
            assertThat(table.get("storeId").asLong()).isEqualTo(1L);
        }
    }

    @Test
    @DisplayName("店长可看本店桌台二维码（table:manage），越店 403，返回内容不含密钥")
    void managerCanReadOwnTableQrCodeButNotOthers() throws Exception {
        String token = managerToken();

        var own = mockMvc.perform(get("/api/admin/tables/1/qr-code")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(own.getStatus()).isEqualTo(200);
        String content = body(own.getContentAsString(StandardCharsets.UTF_8)).get("data").asText();
        assertThat(content).contains("pages/menu?storeId=1").contains("tableId=1").contains("sig=");
        assertThat(content).doesNotContain("test-only-qr-sign-secret");
        // 只暴露本店标识，不夹带密钥或其他门店
        assertThat(content).doesNotContain("storeId=2").doesNotContain("storeId=3");

        // 别家门店的桌台（S002 的 B01，id=3）
        var other = mockMvc.perform(get("/api/admin/tables/3/qr-code")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        assertThat(other.getStatus()).isEqualTo(403);
        assertThat(body(other.getContentAsString(StandardCharsets.UTF_8)).get("data").isNull()).isTrue();
    }

    @Test
    @DisplayName("门店下仍有桌台时停用门店被拒绝（4004）")
    void cannotDisableStoreWithTables() throws Exception {
        var response = mockMvc.perform(patch("/api/admin/stores/1/status")
                        .header("Authorization", "Bearer " + hqToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"businessStatus\":0}"))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(body(response.getContentAsString(StandardCharsets.UTF_8)).get("code").asInt()).isEqualTo(4004);
    }

    private String hqToken() throws Exception {
        return login("admin", "Admin@123");
    }

    private String managerToken() throws Exception {
        return login("manager01", "Store@123");
    }

    private String login(String username, String password) throws Exception {
        String payload = objectMapper.writeValueAsString(java.util.Map.of("username", username, "password", password));
        String content = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return body(content).get("data").get("token").asText();
    }


    private JsonNode body(String json) throws Exception {
        return objectMapper.readTree(json);
    }

    private JsonNode body(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder)
            throws Exception {
        String content = mockMvc.perform(builder).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return body(content);
    }
}