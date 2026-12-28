package com.example.back_end.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.back_end.dto.cache.CachedWrappers;
import com.example.back_end.dto.response.AccountResponse;
import com.example.back_end.entity.Account;
import com.example.back_end.mapper.AccountMapper;
import com.example.back_end.service.BookOwnershipGuard;
import com.example.back_end.service.IAccountService;
import com.example.back_end.utils.SafeCacheOps;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;

@Service
public class AccountServiceImpl extends ServiceImpl<AccountMapper, Account> implements IAccountService {

    public static final String CACHE_NAME = "accounts";

    private final BookOwnershipGuard bookOwnershipGuard;
    private final CacheManager cacheManager;

    @Autowired
    public AccountServiceImpl(
            BookOwnershipGuard bookOwnershipGuard, @Autowired(required = false) CacheManager cacheManager) {
        this.bookOwnershipGuard = bookOwnershipGuard;
        this.cacheManager = cacheManager;
    }

    @Override
    public List<AccountResponse> listByBookId(Long bookId) {
        bookOwnershipGuard.requireOwned(bookId);
        CachedWrappers.AccountList cached =
                SafeCacheOps.get(cacheManager, CACHE_NAME, bookId, CachedWrappers.AccountList.class);
        if (cached != null && cached.items() != null) {
            return cached.items();
        }
        List<AccountResponse> list =
                lambdaQuery().eq(Account::getBookId, bookId).orderByAsc(Account::getSortOrder).list().stream()
                        .map(AccountResponse::from)
                        .toList();
        SafeCacheOps.put(cacheManager, CACHE_NAME, bookId, new CachedWrappers.AccountList(list));
        return list;
    }
}
