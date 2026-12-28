package com.example.back_end.dto.cache;

import com.example.back_end.dto.response.AccountResponse;
import com.example.back_end.dto.response.CategoryResponse;
import java.util.List;

/**
 * 具象缓存包装类型，确保 Redis JacksonSerializer 白名单反序列化时保留完整泛型类型信息。
 */
public final class CachedWrappers {

    private CachedWrappers() {}

    public record OwnedBookIds(List<Long> ids) {}

    public record CategoryList(List<CategoryResponse> items) {}

    public record AccountList(List<AccountResponse> items) {}
}
