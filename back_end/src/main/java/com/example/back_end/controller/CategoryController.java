package com.example.back_end.controller;

import com.example.back_end.common.Result;
import com.example.back_end.dto.request.CategoryRequest;
import com.example.back_end.dto.response.CategoryResponse;
import com.example.back_end.service.IUserCategoryService;
import com.example.back_end.utils.HashUtils;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/categories")
public class CategoryController {
    private final IUserCategoryService userCategoryService;

    public CategoryController(IUserCategoryService userCategoryService) {
        this.userCategoryService = userCategoryService;
    }

    @GetMapping
    public ResponseEntity<Result<List<CategoryResponse>>> list(
            @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch) {
        List<CategoryResponse> categories = userCategoryService.listAll();
        String etag = computeEtag(categories);
        if (matchesEtag(etag, ifNoneMatch)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).build();
        }
        return ResponseEntity.ok().eTag(etag).body(Result.ok(categories));
    }

    @PostMapping
    public Result<CategoryResponse> create(@Valid @RequestBody CategoryRequest req) {
        return Result.ok("添加成功", userCategoryService.create(req));
    }

    @PutMapping("/{id}")
    public Result<CategoryResponse> update(@PathVariable Long id, @Valid @RequestBody CategoryRequest req) {
        return Result.ok("修改成功", userCategoryService.update(id, req));
    }

    @PutMapping("/reorder")
    public Result<Void> reorder(@RequestBody(required = false) Map<String, List<Long>> body) {
        userCategoryService.reorder(body != null ? body.get("ids") : null);
        return Result.ok();
    }

    @GetMapping("/{id}/transaction-count")
    public Result<Map<String, Long>> getTransactionCount(@PathVariable Long id) {
        long count = userCategoryService.countTransactions(id);
        return Result.ok(Map.of("count", count));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(
            @PathVariable Long id,
            @RequestParam(value = "targetCategoryId", required = false) Long targetCategoryId,
            @RequestParam(value = "target_category_id", required = false) Long targetCategoryIdSnake,
            @RequestParam(value = "deleteTransactions", required = false) Boolean deleteTransactions,
            @RequestParam(value = "delete_transactions", required = false) Boolean deleteTransactionsSnake,
            @RequestBody(required = false) Map<String, Object> body) {
        Long finalTargetId = targetCategoryId != null ? targetCategoryId : targetCategoryIdSnake;
        Boolean finalDeleteTx = deleteTransactions != null ? deleteTransactions : deleteTransactionsSnake;

        if (body != null) {
            if (finalTargetId == null) {
                Object val = body.getOrDefault("targetCategoryId", body.get("target_category_id"));
                if (val != null) {
                    try {
                        finalTargetId = Long.valueOf(val.toString().trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            if (finalDeleteTx == null) {
                Object val = body.getOrDefault("deleteTransactions", body.get("delete_transactions"));
                if (val != null) {
                    finalDeleteTx = Boolean.valueOf(val.toString().trim());
                }
            }
        }
        if (finalDeleteTx == null) {
            finalDeleteTx = false;
        }

        userCategoryService.delete(id, finalTargetId, finalDeleteTx);
        return Result.ok("删除成功", null);
    }

    /**
     * 规范化比对 If-None-Match 与未加引号的 ETag：Spring ResponseEntity.eTag() 会自动包双引号，
     * 客户端回传的 If-None-Match 可能为 "abc"、W/"abc" 或多值逗号列表。
     */
    private boolean matchesEtag(String rawEtag, String ifNoneMatch) {
        if (ifNoneMatch == null || ifNoneMatch.isBlank()) {
            return false;
        }
        for (String candidate : ifNoneMatch.split(",")) {
            String normalized = candidate.trim();
            if (normalized.startsWith("W/") || normalized.startsWith("w/")) {
                normalized = normalized.substring(2).trim();
            }
            if (normalized.length() >= 2 && normalized.startsWith("\"") && normalized.endsWith("\"")) {
                normalized = normalized.substring(1, normalized.length() - 1);
            }
            if (rawEtag.equals(normalized) || "*".equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    private String computeEtag(List<CategoryResponse> categories) {
        StringBuilder sb = new StringBuilder(categories.size() * 48);
        for (CategoryResponse c : categories) {
            sb.append(c.id())
                    .append(':')
                    .append(c.name())
                    .append(':')
                    .append(c.type())
                    .append(':')
                    .append(c.icon())
                    .append(':')
                    .append(c.color())
                    .append(':')
                    .append(c.parent_id())
                    .append(':')
                    .append(c.is_system())
                    .append(':')
                    .append(c.sort_order())
                    .append(':')
                    .append(c.visible())
                    .append(',');
        }
        return HashUtils.sha256Hex(sb.toString()).substring(0, 16);
    }
}
