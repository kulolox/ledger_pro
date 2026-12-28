package com.example.back_end.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.back_end.service.IVerificationCodeService;
import com.example.back_end.utils.RsaUtils;
import jakarta.servlet.Filter;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 全量接口端到端契约校验测试：
 * 覆盖全部 9 个 Controller 的 32 个 HTTP 接口（含导入/导出 CSV/Excel/JSON 全链路、ETag 304、
 * RSA 加密认证、401 鉴权、参数异常返回码），使用独立测试账号并在末尾通过 DELETE /user/account 彻底清理。
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("All Backend API Endpoints End-to-End Verification")
class AllEndpointsContractTest {

    @Autowired
    WebApplicationContext wac;

    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter springSecurityFilterChain;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    RsaUtils rsaUtils;

    @Autowired
    IVerificationCodeService verificationCodeService;

    MockMvc mockMvc;

    @BeforeEach
    void setup() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(wac)
                .addFilters(springSecurityFilterChain)
                .build();
    }

    private String encryptWithPublicKey(String publicKeyBase64, String plaintext) throws Exception {
        byte[] keyBytes = Base64.getDecoder().decode(publicKeyBase64);
        PublicKey publicKey = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(keyBytes));
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
        cipher.init(
                Cipher.ENCRYPT_MODE,
                publicKey,
                new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
        return Base64.getEncoder().encodeToString(cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8)));
    }

    private JsonNode parseJson(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("端到端校验全部 32 个接口（含导入导出三格式往返与边界异常）")
    void verifyAllApiEndpointsEndToEnd() throws Exception {
        // 1. HealthController: GET /health
        JsonNode health = parseJson(
                mockMvc.perform(get("/health")).andExpect(status().isOk()).andReturn());
        assertEquals(200, health.get("code").asInt());
        assertEquals("UP", health.get("data").get("status").asText());

        // 2. SystemController: GET /system/version/check & /system/version/download
        JsonNode version = parseJson(mockMvc.perform(get("/system/version/check")
                        .param("currentVersion", "1.0.0")
                        .param("currentVersionCode", "100"))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals(200, version.get("code").asInt());
        assertTrue(version.get("data").has("latestVersion"));

        int dlStatus = mockMvc.perform(get("/system/version/download"))
                .andReturn()
                .getResponse()
                .getStatus();
        assertTrue(dlStatus == 200 || dlStatus == 302 || dlStatus == 404, "unexpected status: " + dlStatus);

        // 3. Unauthenticated protected route must return HTTP 401
        mockMvc.perform(get("/account-books")).andExpect(status().isUnauthorized());

        // 4. AuthController: GET /auth/public-key & GET /auth/captcha
        JsonNode pkRes = parseJson(mockMvc.perform(get("/auth/public-key"))
                .andExpect(status().isOk())
                .andReturn());
        String publicKey = pkRes.get("data").get("publicKey").asText();
        assertFalse(publicKey.isBlank());

        JsonNode captchaRes = parseJson(
                mockMvc.perform(get("/auth/captcha")).andExpect(status().isOk()).andReturn());
        assertEquals(200, captchaRes.get("code").asInt());
        assertFalse(captchaRes.get("data").get("captchaKey").asText().isBlank());

        // 5. AuthController: POST /auth/send-register-code (invalid captcha -> 400)
        JsonNode badRegCode = parseJson(mockMvc.perform(post("/auth/send-register-code")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email",
                                "invalid_cap_" + UUID.randomUUID().toString().substring(0, 8) + "@example.com",
                                "captchaKey",
                                "wrong",
                                "captchaCode",
                                "0000"))))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals(400, badRegCode.get("code").asInt());

        // 6. AuthController: POST /auth/register (isolated test account)
        String email = "api_verify_" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        String initialPwd = "TestPass123";
        String updatedPwd = "NewPass456";
        verificationCodeService.saveRegisterCode(email, "654321", 300);

        JsonNode registerRes = parseJson(mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email",
                                email,
                                "password",
                                encryptWithPublicKey(publicKey, initialPwd),
                                "nickname",
                                "API校验账号",
                                "code",
                                "654321"))))
                .andExpect(status().isOk())
                .andReturn());
        assertEquals(200, registerRes.get("code").asInt(), registerRes.toString());
        String token = registerRes.get("data").get("token").asText();
        String refreshToken = registerRes.get("data").get("refreshToken").asText();

        try {
            // 7. AuthController: POST /auth/login (wrong password -> 401; valid -> 200)
            JsonNode badLogin = parseJson(mockMvc.perform(post("/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "email", email, "password", encryptWithPublicKey(publicKey, "WrongPwd999")))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(401, badLogin.get("code").asInt());
            assertTrue(badLogin.get("message").asText().contains("密码"));

            JsonNode okLogin = parseJson(mockMvc.perform(post("/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(
                                    Map.of("email", email, "password", encryptWithPublicKey(publicKey, initialPwd)))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, okLogin.get("code").asInt());
            token = okLogin.get("data").get("token").asText();
            refreshToken = okLogin.get("data").get("refreshToken").asText();

            // 8. AuthController: POST /auth/refresh
            JsonNode refreshRes = parseJson(mockMvc.perform(post("/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("refresh_token", refreshToken))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, refreshRes.get("code").asInt());
            token = refreshRes.get("data").get("token").asText();
            refreshToken = refreshRes.get("data").get("refreshToken").asText();

            // 9. AuthController: POST /auth/send-reset-code & /auth/reset-password (validation check)
            JsonNode badResetSend = parseJson(mockMvc.perform(post("/auth/send-reset-code")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("email", "not-an-email"))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(400, badResetSend.get("code").asInt());

            JsonNode badResetPwd = parseJson(mockMvc.perform(post("/auth/reset-password")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "email",
                                    email,
                                    "code",
                                    "000000",
                                    "new_password",
                                    encryptWithPublicKey(publicKey, updatedPwd)))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(400, badResetPwd.get("code").asInt());

            String bearer = "Bearer " + token;

            // 10. UserController: GET /user/info, PUT /user/info, PUT /user/password
            JsonNode userInfo = parseJson(mockMvc.perform(get("/user/info").header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, userInfo.get("code").asInt());
            assertEquals(email, userInfo.get("data").get("email").asText());

            JsonNode updatedUser = parseJson(mockMvc.perform(put("/user/info")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("nickname", "已更新昵称"))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, updatedUser.get("code").asInt());
            assertEquals("已更新昵称", updatedUser.get("data").get("nickname").asText());

            JsonNode pwdChangeRes = parseJson(mockMvc.perform(put("/user/password")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "old_password", encryptWithPublicKey(publicKey, initialPwd),
                                    "new_password", encryptWithPublicKey(publicKey, updatedPwd)))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, pwdChangeRes.get("code").asInt());

            // 11. AccountBookController: GET / POST / PUT /account-books
            JsonNode booksRes = parseJson(mockMvc.perform(get("/account-books").header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, booksRes.get("code").asInt());
            String defaultBookId = booksRes.get("data").get(0).get("id").asText();

            JsonNode createdBook = parseJson(mockMvc.perform(post("/account-books")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("name", "测试副账本", "type", 1))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, createdBook.get("code").asInt());
            String secondBookId = createdBook.get("data").get("id").asText();

            JsonNode updatedBook = parseJson(mockMvc.perform(put("/account-books/" + secondBookId)
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("name", "副账本改名", "type", 1))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, updatedBook.get("code").asInt());
            assertEquals("副账本改名", updatedBook.get("data").get("name").asText());

            // 12. AccountController: GET /accounts?book_id=
            JsonNode accountsRes = parseJson(mockMvc.perform(
                            get("/accounts").param("book_id", defaultBookId).header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, accountsRes.get("code").asInt());
            String accountId = accountsRes.get("data").get(0).get("id").asText();

            // 13. CategoryController: GET (ETag + 304), POST, PUT, PUT /reorder, GET /transaction-count, DELETE
            MvcResult catFirst = mockMvc.perform(get("/categories").header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn();
            String etag = catFirst.getResponse().getHeader("ETag");
            assertNotNull(etag);
            JsonNode catsRes = parseJson(catFirst);
            assertEquals(200, catsRes.get("code").asInt());
            String expenseCatId = catsRes.get("data").get(0).get("id").asText();

            mockMvc.perform(get("/categories").header("Authorization", bearer).header("If-None-Match", etag))
                    .andExpect(status().isNotModified());

            JsonNode createdCat = parseJson(mockMvc.perform(post("/categories")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(
                                    Map.of("name", "临时测试分类", "type", 0, "icon", "🧪", "color", "#123456"))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, createdCat.get("code").asInt());
            String customCatId = createdCat.get("data").get("id").asText();

            JsonNode updatedCat = parseJson(mockMvc.perform(put("/categories/" + customCatId)
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("name", "临时分类改名"))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, updatedCat.get("code").asInt());

            JsonNode reorderRes = parseJson(mockMvc.perform(put("/categories/reorder")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("ids", List.of(customCatId)))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, reorderRes.get("code").asInt());

            JsonNode catCount = parseJson(mockMvc.perform(get("/categories/" + customCatId + "/transaction-count")
                            .header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(0L, catCount.get("data").get("count").asLong());

            JsonNode delCat = parseJson(
                    mockMvc.perform(delete("/categories/" + customCatId).header("Authorization", bearer))
                            .andExpect(status().isOk())
                            .andReturn());
            assertEquals(200, delCat.get("code").asInt());

            // 14. TransactionController: CRUD + batch CRUD + list + search
            JsonNode createTx = parseJson(mockMvc.perform(post("/transactions")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "book_id",
                                    defaultBookId,
                                    "type",
                                    0,
                                    "amount",
                                    3580,
                                    "account_id",
                                    accountId,
                                    "category_id",
                                    expenseCatId,
                                    "remark",
                                    "单笔测试午餐",
                                    "trans_time",
                                    "2026-12-28 12:30:00"))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, createTx.get("code").asInt());
            String txId = createTx.get("data").get("id").asText();

            JsonNode updateTx = parseJson(mockMvc.perform(put("/transactions/" + txId)
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "book_id",
                                    defaultBookId,
                                    "type",
                                    0,
                                    "amount",
                                    4200,
                                    "account_id",
                                    accountId,
                                    "category_id",
                                    expenseCatId,
                                    "remark",
                                    "更新后午餐",
                                    "trans_time",
                                    "2026-12-28 13:00:00"))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, updateTx.get("code").asInt());
            assertEquals(4200, updateTx.get("data").get("amount").asInt());

            JsonNode batchCreate = parseJson(mockMvc.perform(post("/transactions/batch")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "items",
                                    List.of(Map.of(
                                            "book_id",
                                            defaultBookId,
                                            "type",
                                            1,
                                            "amount",
                                            50000,
                                            "account_id",
                                            accountId,
                                            "category_id",
                                            expenseCatId,
                                            "remark",
                                            "批量记录",
                                            "trans_time",
                                            "2026-12-28 15:00:00"))))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, batchCreate.get("code").asInt());
            String batchTxId =
                    batchCreate.get("data").get("list").get(0).get("id").asText();

            JsonNode batchUpdate = parseJson(mockMvc.perform(put("/transactions/batch")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "items", List.of(Map.of("id", batchTxId, "amount", 55000, "remark", "批量更新后"))))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, batchUpdate.get("code").asInt());
            assertEquals(1, batchUpdate.get("data").get("count").asInt());

            JsonNode listRes = parseJson(mockMvc.perform(get("/transactions")
                            .param("book_id", defaultBookId)
                            .param("month", "2026-12")
                            .header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, listRes.get("code").asInt());
            assertEquals(2, listRes.get("data").get("total").asInt());

            JsonNode badMonthList = parseJson(mockMvc.perform(get("/transactions")
                            .param("book_id", defaultBookId)
                            .param("month", "2026-13")
                            .header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(400, badMonthList.get("code").asInt());

            JsonNode searchRes = parseJson(mockMvc.perform(get("/transactions/search")
                            .param("book_id", defaultBookId)
                            .param("keyword", "午餐")
                            .param("date_from", "2026-12-01")
                            .param("date_to", "2026-12-31")
                            .header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, searchRes.get("code").asInt());
            assertEquals(1, searchRes.get("data").get("total").asInt());

            // 15. IMPORT / EXPORT / TEMPLATE: 全三格式 (CSV / Excel / JSON) 模板下载 -> 导入 -> 导出 -> 回导入
            for (String fmt : List.of("csv", "excel", "json")) {
                MvcResult tpl = mockMvc.perform(get("/transactions/template")
                                .param("format", fmt)
                                .header("Authorization", bearer))
                        .andExpect(status().isOk())
                        .andReturn();
                byte[] tplBytes = tpl.getResponse().getContentAsByteArray();
                assertTrue(tplBytes.length > 0, "Template empty for format=" + fmt);
                assertNotNull(tpl.getResponse().getHeader("Content-Disposition"));

                // 直接用下载的模板回导入
                MockMultipartFile tplUpload =
                        new MockMultipartFile("file", "tpl." + fmt, "application/octet-stream", tplBytes);
                JsonNode impTpl = parseJson(mockMvc.perform(multipart("/transactions/import")
                                .file(tplUpload)
                                .param("book_id", defaultBookId)
                                .param("format", fmt)
                                .header("Authorization", bearer))
                        .andExpect(status().isOk())
                        .andReturn());
                assertEquals(200, impTpl.get("code").asInt(), "Import template failed for " + fmt + ": " + impTpl);
                assertEquals(1, impTpl.get("data").get("imported").asInt());

                // 按月导出
                MvcResult expMonth = mockMvc.perform(get("/transactions/export")
                                .param("book_id", defaultBookId)
                                .param("month", "2026-12")
                                .param("format", fmt)
                                .header("Authorization", bearer))
                        .andExpect(status().isOk())
                        .andReturn();
                byte[] expBytes = expMonth.getResponse().getContentAsByteArray();
                assertTrue(expBytes.length > 0, "Export month empty for format=" + fmt);
                assertNotNull(expMonth.getResponse().getHeader("Content-Disposition"));

                // 用导出的真实账单文件回导入到副账本
                MockMultipartFile expUpload =
                        new MockMultipartFile("file", "exp." + fmt, "application/octet-stream", expBytes);
                JsonNode impExp = parseJson(mockMvc.perform(multipart("/transactions/import")
                                .file(expUpload)
                                .param("book_id", secondBookId)
                                .param("format", fmt)
                                .header("Authorization", bearer))
                        .andExpect(status().isOk())
                        .andReturn());
                assertEquals(200, impExp.get("code").asInt(), "Re-import export failed for " + fmt + ": " + impExp);
                assertTrue(impExp.get("data").get("imported").asInt() >= 2);
            }

            // 按年导出 + 非法格式/参数校验
            mockMvc.perform(get("/transactions/export")
                            .param("book_id", defaultBookId)
                            .param("year", "2026")
                            .param("format", "excel")
                            .header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andExpect(header().exists("Content-Disposition"));

            JsonNode badExport = parseJson(mockMvc.perform(get("/transactions/export")
                            .param("book_id", defaultBookId)
                            .param("month", "2026-99")
                            .param("format", "csv")
                            .header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(400, badExport.get("code").asInt());

            // 16. StatisticsController: monthly / yearly / trend
            JsonNode statsMonthly = parseJson(mockMvc.perform(get("/statistics/monthly")
                            .param("book_id", defaultBookId)
                            .param("month", "2026-12")
                            .header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, statsMonthly.get("code").asInt());
            assertEquals(4200L, statsMonthly.get("data").get("total_expense").asLong());

            JsonNode statsMonthlyBad = parseJson(mockMvc.perform(get("/statistics/monthly")
                            .param("book_id", defaultBookId)
                            .param("month", "2026-13")
                            .header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(400, statsMonthlyBad.get("code").asInt());

            JsonNode statsYearly = parseJson(mockMvc.perform(get("/statistics/yearly")
                            .param("book_id", defaultBookId)
                            .param("year", "2026")
                            .header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, statsYearly.get("code").asInt());

            JsonNode statsTrend = parseJson(mockMvc.perform(get("/statistics/trend")
                            .param("book_id", defaultBookId)
                            .param("months", "6")
                            .header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, statsTrend.get("code").asInt());
            assertEquals(6, statsTrend.get("data").get("months").size());

            // 17. Transaction delete & batch-delete
            JsonNode batchDel = parseJson(mockMvc.perform(post("/transactions/batch-delete")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("ids", List.of(batchTxId)))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, batchDel.get("code").asInt());
            assertEquals(1, batchDel.get("data").get("count").asInt());

            JsonNode singleDel =
                    parseJson(mockMvc.perform(delete("/transactions/" + txId).header("Authorization", bearer))
                            .andExpect(status().isOk())
                            .andReturn());
            assertEquals(200, singleDel.get("code").asInt());

            // 18. GlobalExceptionHandler 规范校验（缺参 400 / 类型错 400 / 方法错 405）
            JsonNode missingParam = parseJson(mockMvc.perform(
                            get("/transactions").param("book_id", defaultBookId).header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(400, missingParam.get("code").asInt());
            assertTrue(missingParam.get("message").asText().contains("month"));

            JsonNode typeMismatch = parseJson(mockMvc.perform(
                            get("/accounts").param("book_id", "not_a_number").header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(400, typeMismatch.get("code").asInt());

            JsonNode wrongMethod = parseJson(mockMvc.perform(delete("/health").header("Authorization", bearer))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(405, wrongMethod.get("code").asInt());

            // 19. UserController: DELETE /user/account (先清理数据) + AuthController: POST /auth/logout
            JsonNode deleteAcc =
                    parseJson(mockMvc.perform(delete("/user/account").header("Authorization", bearer))
                            .andExpect(status().isOk())
                            .andReturn());
            assertEquals(200, deleteAcc.get("code").asInt());

            JsonNode logoutRes = parseJson(mockMvc.perform(post("/auth/logout")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("refresh_token", refreshToken))))
                    .andExpect(status().isOk())
                    .andReturn());
            assertEquals(200, logoutRes.get("code").asInt());

            // 已拉黑 token 必须返回 401
            mockMvc.perform(get("/account-books").header("Authorization", bearer))
                    .andExpect(status().isUnauthorized());
        } catch (Throwable t) {
            // 兜底清理隔离测试账号，避免污染数据库
            try {
                mockMvc.perform(delete("/user/account").header("Authorization", "Bearer " + token));
            } catch (Exception ignored) {
            }
            throw t;
        }
    }
}
