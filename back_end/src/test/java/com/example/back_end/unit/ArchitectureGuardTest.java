package com.example.back_end.unit;

import static org.junit.jupiter.api.Assertions.*;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.example.back_end.common.Result;
import com.example.back_end.config.JacksonConfig;
import com.example.back_end.config.JwtAuthFilter;
import jakarta.validation.Valid;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Repository;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RequestBody;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 后端架构与业务强约束守护测试。
 * 将原 AGENTS.md 中可静态/反射校验的非结构化文字规则全部固化为可执行断言。
 */
class ArchitectureGuardTest {

    private static final Path BACK_END_ROOT = Path.of("").toAbsolutePath();
    private static final Path MAIN_JAVA = BACK_END_ROOT.resolve("src/main/java/com/example/back_end");

    @Test
    void snowflakeLongIdsMustSerializeAsJsonStrings() throws Exception {
        JacksonConfig config = new JacksonConfig();
        ObjectMapper mapper =
                JsonMapper.builder().addModule(config.longToStringModule()).build();

        long primitiveId = 1901234567890123456L;
        Long boxedId = 1901234567890123457L;
        BigInteger bigId = new BigInteger("1901234567890123458");

        String json = mapper.writeValueAsString(Map.of(
                "primitiveId", primitiveId,
                "boxedId", boxedId,
                "bigId", bigId));

        assertTrue(json.contains("\"primitiveId\":\"1901234567890123456\""), "primitive long 必须序列化为字符串: " + json);
        assertTrue(json.contains("\"boxedId\":\"1901234567890123457\""), "Long 必须序列化为字符串: " + json);
        assertTrue(json.contains("\"bigId\":\"1901234567890123458\""), "BigInteger 必须序列化为字符串: " + json);
    }

    @Test
    void jwtAuthFilterMustNotBeComponentScanned() {
        assertFalse(
                JwtAuthFilter.class.isAnnotationPresent(Component.class),
                "JwtAuthFilter 严禁标注 @Component，防止被容器与 SecurityFilterChain 重复注册");
        assertFalse(JwtAuthFilter.class.isAnnotationPresent(Service.class));
        assertFalse(JwtAuthFilter.class.isAnnotationPresent(Repository.class));
    }

    @Test
    void securityConfigRequestMatchersMustNotDuplicateContextPath() throws IOException {
        Path securityConfig = MAIN_JAVA.resolve("config/SecurityConfig.java");
        String source = Files.readString(securityConfig);
        Matcher m = Pattern.compile("requestMatchers\\s*\\(([^)]*)\\)").matcher(source);
        while (m.find()) {
            assertFalse(
                    m.group(1).contains("/api/v1"),
                    "SecurityConfig requestMatchers() 不应重复包含 context-path '/api/v1': " + m.group(0));
        }
    }

    @Test
    void entityFieldsMustObeyIdAmountAndSoftDeleteRules() throws Exception {
        Path entityDir = MAIN_JAVA.resolve("entity");
        List<String> violations = new ArrayList<>();

        try (Stream<Path> paths = Files.list(entityDir)) {
            for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String className = "com.example.back_end.entity."
                        + file.getFileName().toString().replace(".java", "");
                Class<?> clazz = Class.forName(className);

                boolean hasTableLogicDeleted = false;
                for (Field field : clazz.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) continue;
                    String name = field.getName();
                    Class<?> type = field.getType();

                    if (name.equals("id") || name.endsWith("Id")) {
                        if (type != Long.class && type != long.class) {
                            violations.add(
                                    clazz.getSimpleName() + "." + name + " 必须为 Long，当前为 " + type.getSimpleName());
                        }
                    }
                    if (name.equals("amount") || name.toLowerCase().contains("balance")) {
                        if (type == Float.class
                                || type == float.class
                                || type == Double.class
                                || type == double.class) {
                            violations.add(clazz.getSimpleName() + "." + name + " 严禁使用浮点型存储金额");
                        }
                    }
                    if (name.equals("deleted") && field.isAnnotationPresent(TableLogic.class)) {
                        hasTableLogicDeleted = true;
                    }
                }

                if (!clazz.getSimpleName().equals("TokenBlacklist") && !hasTableLogicDeleted) {
                    violations.add(clazz.getSimpleName() + " 缺少 @TableLogic deleted 逻辑删除字段");
                }
            }
        }

        assertTrue(violations.isEmpty(), "实体规范违规:\n" + String.join("\n", violations));
    }

    @Test
    void controllersMustFollowLayeringValidationAndResultContract() throws Exception {
        Path controllerDir = MAIN_JAVA.resolve("controller");
        List<String> violations = new ArrayList<>();

        try (Stream<Path> paths = Files.list(controllerDir)) {
            for (Path file :
                    paths.filter(p -> p.toString().endsWith("Controller.java")).toList()) {
                String className = "com.example.back_end.controller."
                        + file.getFileName().toString().replace(".java", "");
                Class<?> clazz = Class.forName(className);

                // 1. Controller 严禁直接依赖 MyBatis Mapper
                for (Field field : clazz.getDeclaredFields()) {
                    if (field.getType().getPackageName().startsWith("com.example.back_end.mapper")) {
                        violations.add(clazz.getSimpleName() + " 直接注入了 "
                                + field.getType().getSimpleName() + "，违反分层规范");
                    }
                }

                // 2. 公开接口返回值统一为 Result<?>（除流式导出 void / ResponseEntity）
                // 3. 所有 dto.request.* 的 @RequestBody 必须标注 @Valid 或 @Validated
                for (Method method : clazz.getDeclaredMethods()) {
                    if (!Modifier.isPublic(method.getModifiers())) continue;
                    Class<?> ret = method.getReturnType();
                    if (ret != Result.class && ret != void.class && ret != ResponseEntity.class) {
                        violations.add(clazz.getSimpleName() + "." + method.getName() + " 返回类型非 Result: "
                                + ret.getSimpleName());
                    }
                    for (Parameter param : method.getParameters()) {
                        if (param.isAnnotationPresent(RequestBody.class)
                                && param.getType().getName().startsWith("com.example.back_end.dto.request.")) {
                            boolean validated = param.isAnnotationPresent(Valid.class)
                                    || param.isAnnotationPresent(Validated.class);
                            if (!validated) {
                                violations.add(clazz.getSimpleName() + "." + method.getName() + " 参数 "
                                        + param.getType().getSimpleName() + " 缺少 @Valid");
                            }
                        }
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(), "Controller 规范违规:\n" + String.join("\n", violations));
    }

    @Test
    void servicesMustNotUseGlobalCacheEvictOrMutateSystemCategoryTable() throws IOException {
        Path serviceImplDir = MAIN_JAVA.resolve("service/impl");
        List<String> violations = new ArrayList<>();

        try (Stream<Path> paths = Files.list(serviceImplDir)) {
            for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                if (Pattern.compile("@CacheEvict\\s*\\([^)]*allEntries\\s*=\\s*true")
                        .matcher(source)
                        .find()) {
                    violations.add(file.getFileName() + ": 严禁使用 @CacheEvict(allEntries = true) 误伤全局租户缓存");
                }
                if (Pattern.compile("\\bcache\\.clear\\s*\\(\\s*\\)")
                        .matcher(source)
                        .find()) {
                    violations.add(file.getFileName() + ": 严禁调用 cache.clear() 清空全局租户缓存，请改用按账本版本号失效");
                }
                if (Pattern.compile("categoryMapper\\.(insert|update|delete)")
                        .matcher(source)
                        .find()) {
                    violations.add(file.getFileName() + ": 严禁直接修改只读系统模板表 category");
                }
            }
        }

        assertTrue(violations.isEmpty(), "Service 规范违规:\n" + String.join("\n", violations));
    }

    @Test
    void schemaSqlMustEnforceDatabaseDesignRules() throws IOException {
        Path schemaPath = BACK_END_ROOT.getParent().resolve("document/specs/schema.sql");
        assertTrue(Files.exists(schemaPath), "未找到 schema.sql: " + schemaPath);
        String sql = Files.readString(schemaPath);

        assertTrue(sql.contains("CHARSET=utf8mb4"), "schema.sql 必须使用 utf8mb4 字符集");
        assertFalse(
                Pattern.compile("\\b(FLOAT|DOUBLE)\\b", Pattern.CASE_INSENSITIVE)
                        .matcher(sql)
                        .find(),
                "schema.sql 严禁使用 FLOAT/DOUBLE 存储金额");

        // 布尔与状态字段必须使用 TINYINT，严禁 INT
        for (String col : List.of("deleted", "type", "visible", "is_system", "is_include_total")) {
            Pattern badIntCol = Pattern.compile("`" + col + "`\\s+INT\\b", Pattern.CASE_INSENSITIVE);
            assertFalse(badIntCol.matcher(sql).find(), "列 `" + col + "` 必须使用 TINYINT，严禁使用 INT");
        }

        // user.email 必须有 UNIQUE KEY
        assertTrue(
                Pattern.compile("UNIQUE\\s+KEY\\s+`[^`]+`\\s*\\(`email`\\)", Pattern.CASE_INSENSITIVE)
                        .matcher(sql)
                        .find(),
                "user.email 必须建立物理 UNIQUE KEY");

        // transaction 表核心索引检查与索引总数 <= 5
        Matcher txTable = Pattern.compile(
                        "CREATE\\s+TABLE\\s+`transaction`\\s*\\((.*?)\\)\\s*ENGINE=",
                        Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
                .matcher(sql);
        assertTrue(txTable.find(), "未找到 transaction 建表语句");
        String txBody = txTable.group(1);

        assertTrue(
                txBody.contains("(`book_id`, `deleted`, `trans_time`"),
                "transaction 缺少以 (book_id, deleted, trans_time) 为前缀的复合/覆盖索引");
        assertTrue(txBody.contains("(`account_id`)"), "transaction 缺少 account_id 索引");
        assertTrue(
                txBody.contains("(`category_id`)")
                        || txBody.contains("(`category_id`, `book_id`, `deleted`)")
                        || txBody.contains("(`book_id`, `deleted`, `category_id`)"),
                "transaction 缺少 category_id 索引");

        Matcher keyMatcher = Pattern.compile("^\\s*(?:PRIMARY\\s+KEY|UNIQUE\\s+KEY|KEY)\\b", Pattern.MULTILINE)
                .matcher(txBody);
        int keyCount = 0;
        while (keyMatcher.find()) keyCount++;
        assertTrue(keyCount <= 5, "transaction 表索引总数应 <= 5，当前: " + keyCount);
    }
}
