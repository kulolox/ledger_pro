package com.example.back_end.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.back_end.common.BizException;
import com.example.back_end.dto.cache.CachedWrappers;
import com.example.back_end.dto.request.CategoryRequest;
import com.example.back_end.dto.response.CategoryResponse;
import com.example.back_end.entity.Category;
import com.example.back_end.entity.Transaction;
import com.example.back_end.entity.UserCategory;
import com.example.back_end.mapper.CategoryMapper;
import com.example.back_end.mapper.TransactionMapper;
import com.example.back_end.mapper.UserCategoryMapper;
import com.example.back_end.service.BookCacheVersionService;
import com.example.back_end.service.BookOwnershipGuard;
import com.example.back_end.service.IUserCategoryService;
import com.example.back_end.utils.AuthUtils;
import com.example.back_end.utils.SafeCacheOps;
import com.example.back_end.utils.SanitizeUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Slf4j
public class UserCategoryServiceImpl extends ServiceImpl<UserCategoryMapper, UserCategory>
        implements IUserCategoryService {

    public static final String CACHE_NAME = "categories";

    // 使用 ReentrantLock 替代 String.intern() 锁，避免污染常量池及阻塞 Java 21 虚拟线程
    private final ConcurrentHashMap<Long, ReentrantLock> initLocks = new ConcurrentHashMap<>();

    private final CategoryMapper categoryMapper;
    private final TransactionMapper transactionMapper;
    private final BookOwnershipGuard bookOwnershipGuard;
    private final BookCacheVersionService cacheVersionService;
    private final CacheManager cacheManager;

    @Autowired
    public UserCategoryServiceImpl(
            CategoryMapper categoryMapper,
            TransactionMapper transactionMapper,
            BookOwnershipGuard bookOwnershipGuard,
            BookCacheVersionService cacheVersionService,
            @Autowired(required = false) CacheManager cacheManager) {
        this.categoryMapper = categoryMapper;
        this.transactionMapper = transactionMapper;
        this.bookOwnershipGuard = bookOwnershipGuard;
        this.cacheVersionService = cacheVersionService;
        this.cacheManager = cacheManager;
    }

    @Override
    public List<CategoryResponse> listAll() {
        Long userId = AuthUtils.getCurrentUserId();
        CachedWrappers.CategoryList cached =
                SafeCacheOps.get(cacheManager, CACHE_NAME, userId, CachedWrappers.CategoryList.class);
        if (cached != null && cached.items() != null) {
            return cached.items();
        }

        List<UserCategory> list = lambdaQuery()
                .eq(UserCategory::getUserId, userId)
                .orderByAsc(UserCategory::getSortOrder)
                .list();

        if (list.isEmpty()) {
            ReentrantLock lock = initLocks.computeIfAbsent(userId, k -> new ReentrantLock());
            lock.lock();
            try {
                list = lambdaQuery()
                        .eq(UserCategory::getUserId, userId)
                        .orderByAsc(UserCategory::getSortOrder)
                        .list();
                if (list.isEmpty()) {
                    initForUser(userId);
                    list = lambdaQuery()
                            .eq(UserCategory::getUserId, userId)
                            .orderByAsc(UserCategory::getSortOrder)
                            .list();
                }
            } finally {
                lock.unlock();
                initLocks.remove(userId, lock);
            }
        }

        List<CategoryResponse> result =
                list.stream().map(CategoryResponse::from).toList();
        if (!result.isEmpty()) {
            SafeCacheOps.put(cacheManager, CACHE_NAME, userId, new CachedWrappers.CategoryList(result));
        }
        return result;
    }

    @Override
    @Transactional
    public CategoryResponse create(CategoryRequest req) {
        if (req.name() == null || req.name().isBlank()) {
            throw new BizException("分类名称不能为空");
        }
        if (req.type() == null || (req.type() != 0 && req.type() != 1)) {
            throw new BizException("无效的分类类型");
        }
        if (req.icon() == null || req.icon().isBlank()) {
            throw new BizException("图标不能为空");
        }
        if (req.color() == null || req.color().isBlank()) {
            throw new BizException("颜色不能为空");
        }

        Long userId = AuthUtils.getCurrentUserId();
        String cleanName = SanitizeUtils.escapeHtml(req.name().trim());
        String cleanIcon = SanitizeUtils.escapeHtml(req.icon());
        String cleanColor = SanitizeUtils.escapeHtml(req.color());

        if (lambdaQuery()
                        .eq(UserCategory::getUserId, userId)
                        .eq(UserCategory::getType, req.type())
                        .eq(UserCategory::getName, cleanName)
                        .count()
                > 0) {
            throw new BizException("同类型下已存在同名分类");
        }

        UserCategory uc = new UserCategory();
        uc.setUserId(userId);
        uc.setName(cleanName);
        uc.setType(req.type());
        uc.setIcon(cleanIcon);
        uc.setColor(cleanColor);
        uc.setParentId(req.parent_id() != null ? req.parent_id() : 0L);
        uc.setIsSystem(0);
        uc.setVisible(1);
        uc.setSortOrder(nextSortOrder(userId, req.type()));
        save(uc);
        evictCategoryCache(userId);
        log.info("创建自定义分类 userId={} name={}", userId, cleanName);
        return CategoryResponse.from(uc);
    }

    @Override
    @Transactional
    public CategoryResponse update(Long id, CategoryRequest req) {
        Long userId = AuthUtils.getCurrentUserId();
        UserCategory uc = getById(id);
        if (uc == null || !uc.getUserId().equals(userId)) {
            throw new BizException("无权操作该分类");
        }
        if (uc.getIsSystem() == 1) {
            if (req.name() != null || req.icon() != null || req.color() != null) {
                throw new BizException("系统分类只允许修改显示状态和排序");
            }
        } else {
            if (req.name() != null) {
                if (req.name().isBlank()) {
                    throw new BizException("分类名称不能为空");
                }
                String cleanName = SanitizeUtils.escapeHtml(req.name().trim());
                if (!cleanName.equals(uc.getName())
                        && lambdaQuery()
                                        .eq(UserCategory::getUserId, userId)
                                        .eq(UserCategory::getType, uc.getType())
                                        .eq(UserCategory::getName, cleanName)
                                        .ne(UserCategory::getId, id)
                                        .count()
                                > 0) {
                    throw new BizException("同类型下已存在同名分类");
                }
                uc.setName(cleanName);
            }
            if (req.icon() != null) uc.setIcon(SanitizeUtils.escapeHtml(req.icon()));
            if (req.color() != null) uc.setColor(SanitizeUtils.escapeHtml(req.color()));
        }
        if (req.visible() != null) uc.setVisible(req.visible());
        if (req.sort_order() != null) uc.setSortOrder(req.sort_order());
        updateById(uc);
        evictCategoryCache(userId);
        log.info("更新分类 userId={} categoryId={}", userId, id);
        return CategoryResponse.from(uc);
    }

    @Override
    public long countTransactions(Long id) {
        Long userId = AuthUtils.getCurrentUserId();
        UserCategory uc = getById(id);
        if (uc == null || !uc.getUserId().equals(userId)) {
            throw new BizException("无权操作该分类");
        }
        Set<Long> bookIds = bookOwnershipGuard.getOwnedBookIds(userId);
        if (bookIds.isEmpty()) {
            return 0L;
        }
        return transactionMapper.selectCount(new LambdaQueryWrapper<Transaction>()
                .in(Transaction::getBookId, bookIds)
                .eq(Transaction::getCategoryId, id));
    }

    @Override
    @Transactional
    public void delete(Long id) {
        delete(id, null, false);
    }

    @Override
    @Transactional
    public void delete(Long id, Long targetCategoryId, Boolean deleteTransactions) {
        Long userId = AuthUtils.getCurrentUserId();
        UserCategory uc = getById(id);
        if (uc == null || !uc.getUserId().equals(userId)) {
            throw new BizException("无权操作该分类");
        }
        if (uc.getIsSystem() == 1) {
            throw new BizException("系统分类不可删除");
        }

        Set<Long> bookIds = bookOwnershipGuard.getOwnedBookIds(userId);
        long txCount = bookIds.isEmpty()
                ? 0L
                : transactionMapper.selectCount(new LambdaQueryWrapper<Transaction>()
                        .in(Transaction::getBookId, bookIds)
                        .eq(Transaction::getCategoryId, id));

        if (txCount > 0) {
            if (Boolean.TRUE.equals(deleteTransactions)) {
                transactionMapper.delete(new LambdaQueryWrapper<Transaction>()
                        .in(Transaction::getBookId, bookIds)
                        .eq(Transaction::getCategoryId, id));
                cacheVersionService.bumpAll(userId, bookIds);
                log.info("删除分类连同账单 userId={} categoryId={} txCount={}", userId, id, txCount);
            } else if (targetCategoryId != null) {
                if (targetCategoryId.equals(id)) {
                    throw new BizException("目标归档分类不能为当前分类");
                }
                UserCategory targetUc = getById(targetCategoryId);
                if (targetUc == null || !targetUc.getUserId().equals(userId)) {
                    targetUc = lambdaQuery()
                            .eq(UserCategory::getUserId, userId)
                            .and(w -> w.eq(UserCategory::getSourceId, targetCategoryId)
                                    .or()
                                    .eq(UserCategory::getId, targetCategoryId))
                            .one();
                }
                if (targetUc == null) {
                    throw new BizException("目标归档分类不存在或无权操作");
                }
                if (targetUc.getId().equals(id)) {
                    throw new BizException("目标归档分类不能为当前分类");
                }
                if (!targetUc.getType().equals(uc.getType())) {
                    throw new BizException("目标归档分类与当前分类类型不一致");
                }

                Long finalTargetCatId = targetUc.getId();
                Transaction updateEntity = new Transaction();
                updateEntity.setCategoryId(finalTargetCatId);

                transactionMapper.update(
                        updateEntity,
                        new LambdaUpdateWrapper<Transaction>()
                                .in(Transaction::getBookId, bookIds)
                                .eq(Transaction::getCategoryId, id));
                cacheVersionService.bumpAll(userId, bookIds);
                log.info(
                        "删除分类并迁移账单 userId={} categoryId={} targetCategoryId={} txCount={}",
                        userId,
                        id,
                        finalTargetCatId,
                        txCount);
            } else {
                throw new BizException("该分类下有关联账单，请选择归档分类或连同账单一起删除");
            }
        }

        removeById(id);
        evictCategoryCache(userId);
        log.info("删除分类 userId={} categoryId={}", userId, id);
    }

    @Override
    @Transactional
    public void reorder(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        Long userId = AuthUtils.getCurrentUserId();
        // 单条 CASE WHEN SQL 批量更新排序，将 N 次串行 UPDATE 压缩为 1 次往返
        baseMapper.batchUpdateSortOrder(userId, ids);
        evictCategoryCache(userId);
    }

    private void evictCategoryCache(Long userId) {
        SafeCacheOps.evict(cacheManager, CACHE_NAME, userId);
    }

    private void initForUser(Long userId) {
        List<Category> templates = categoryMapper.selectList(null);
        List<UserCategory> list = new ArrayList<>(templates.size());
        for (Category t : templates) {
            UserCategory uc = new UserCategory();
            uc.setUserId(userId);
            uc.setName(t.getName());
            uc.setType(t.getType());
            uc.setIcon(t.getIcon());
            uc.setColor(t.getColor());
            uc.setParentId(t.getParentId());
            uc.setIsSystem(1);
            uc.setSortOrder(t.getSortOrder());
            uc.setSourceId(t.getId());
            list.add(uc);
        }
        saveBatch(list);
    }

    private int nextSortOrder(Long userId, Integer type) {
        UserCategory last = lambdaQuery()
                .eq(UserCategory::getUserId, userId)
                .eq(UserCategory::getType, type)
                .orderByDesc(UserCategory::getSortOrder)
                .last("LIMIT 1")
                .one();
        return last != null ? last.getSortOrder() + 1 : 1;
    }
}
