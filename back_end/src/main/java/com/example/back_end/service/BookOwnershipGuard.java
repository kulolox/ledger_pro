package com.example.back_end.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.back_end.common.BizException;
import com.example.back_end.dto.cache.CachedWrappers;
import com.example.back_end.entity.AccountBook;
import com.example.back_end.mapper.AccountBookMapper;
import com.example.back_end.utils.AuthUtils;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;

/**
 * 统一的多账本租户归属守卫：
 * 1. 消除 4 个 Service 重复编写 validateBookOwnership / getOwnedBookIds 的样板代码；
 * 2. 走 idx_owner_deleted 覆盖索引仅查 id，并按 userId 缓存，消除高频 API 与 createBatch 的 N+1 查库。
 */
@Service
@Slf4j
public class BookOwnershipGuard {

    public static final String CACHE_NAME = "ownedBooks";

    private final AccountBookMapper accountBookMapper;
    private final CacheManager cacheManager;

    @Autowired
    public BookOwnershipGuard(
            AccountBookMapper accountBookMapper, @Autowired(required = false) CacheManager cacheManager) {
        this.accountBookMapper = accountBookMapper;
        this.cacheManager = cacheManager;
    }

    public void requireOwned(Long bookId) {
        if (bookId == null) {
            throw new BizException("账本ID不能为空");
        }
        Long userId = AuthUtils.getCurrentUserId();
        if (!getOwnedBookIds(userId).contains(bookId)) {
            throw new BizException("无权访问该账本");
        }
    }

    public void requireAllOwned(Collection<Long> bookIds) {
        if (bookIds == null || bookIds.isEmpty()) {
            return;
        }
        Long userId = AuthUtils.getCurrentUserId();
        Set<Long> owned = getOwnedBookIds(userId);
        for (Long bookId : bookIds) {
            if (bookId == null) {
                throw new BizException("账本ID不能为空");
            }
            if (!owned.contains(bookId)) {
                throw new BizException("无权访问该账本");
            }
        }
    }

    public Set<Long> getOwnedBookIds() {
        return getOwnedBookIds(AuthUtils.getCurrentUserId());
    }

    public Set<Long> getOwnedBookIds(Long userId) {
        if (userId == null) {
            return Set.of();
        }
        Cache cache = cacheManager != null ? cacheManager.getCache(CACHE_NAME) : null;
        if (cache != null) {
            try {
                CachedWrappers.OwnedBookIds cached = cache.get(userId, CachedWrappers.OwnedBookIds.class);
                if (cached != null && cached.ids() != null) {
                    return new LinkedHashSet<>(cached.ids());
                }
            } catch (Exception e) {
                log.warn("读取用户账本归属缓存失败，回源数据库 userId={}", userId, e);
            }
        }

        List<AccountBook> books = accountBookMapper.selectList(
                new LambdaQueryWrapper<AccountBook>().select(AccountBook::getId).eq(AccountBook::getOwnerId, userId));
        List<Long> ids = books == null
                ? List.of()
                : books.stream()
                        .map(AccountBook::getId)
                        .filter(id -> id != null)
                        .toList();

        if (cache != null) {
            try {
                cache.put(userId, new CachedWrappers.OwnedBookIds(ids));
            } catch (Exception e) {
                log.warn("写入用户账本归属缓存失败 userId={}", userId, e);
            }
        }
        return new LinkedHashSet<>(ids);
    }

    public void evictUser(Long userId) {
        if (userId == null || cacheManager == null) {
            return;
        }
        Cache cache = cacheManager.getCache(CACHE_NAME);
        if (cache != null) {
            try {
                cache.evict(userId);
            } catch (Exception e) {
                log.warn("清理用户账本归属缓存失败 userId={}", userId, e);
            }
        }
    }
}
