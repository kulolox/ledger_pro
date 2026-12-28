package com.example.back_end.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.back_end.common.BizException;
import com.example.back_end.dto.request.BatchCreateRequest;
import com.example.back_end.dto.request.BatchDeleteRequest;
import com.example.back_end.dto.request.BatchUpdateRequest;
import com.example.back_end.dto.request.TransactionRequest;
import com.example.back_end.dto.response.TransactionListResponse;
import com.example.back_end.dto.response.TransactionResponse;
import com.example.back_end.entity.Transaction;
import com.example.back_end.mapper.TransactionMapper;
import com.example.back_end.service.BookCacheVersionService;
import com.example.back_end.service.BookOwnershipGuard;
import com.example.back_end.service.ITransactionService;
import com.example.back_end.utils.AuthUtils;
import com.example.back_end.utils.SafeCacheOps;
import com.example.back_end.utils.SanitizeUtils;
import com.example.back_end.utils.TransTimeParser;
import jakarta.servlet.http.HttpServletResponse;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
@Slf4j
public class TransactionServiceImpl extends ServiceImpl<TransactionMapper, Transaction> implements ITransactionService {

    private static final String TX_CACHE_NAME = "transactions";

    private final BookOwnershipGuard bookOwnershipGuard;
    private final BookCacheVersionService cacheVersionService;
    private final CacheManager cacheManager;
    private final TransactionImportExportService importExportService;

    public TransactionServiceImpl(
            BookOwnershipGuard bookOwnershipGuard,
            BookCacheVersionService cacheVersionService,
            CacheManager cacheManager,
            TransactionImportExportService importExportService) {
        this.bookOwnershipGuard = bookOwnershipGuard;
        this.cacheVersionService = cacheVersionService;
        this.cacheManager = cacheManager;
        this.importExportService = importExportService;
    }

    @Override
    @Transactional
    public TransactionResponse create(TransactionRequest req) {
        validateAmountAndType(req.amount(), req.type());
        bookOwnershipGuard.requireOwned(req.book_id());

        Transaction tx = toEntity(req);
        save(tx);
        evictTransactionCache(req.book_id());

        log.info(
                "新增交易 userId={} bookId={} txId={} amount={} type={}",
                AuthUtils.getCurrentUserId(),
                req.book_id(),
                tx.getId(),
                tx.getAmount(),
                tx.getType());
        return TransactionResponse.from(tx);
    }

    @Override
    @Transactional
    public TransactionResponse update(Long id, TransactionRequest req) {
        Transaction tx = getById(id);
        if (tx == null) {
            throw new BizException("交易不存在");
        }
        Long oldBookId = tx.getBookId();
        bookOwnershipGuard.requireOwned(oldBookId);
        if (req.book_id() != null && !req.book_id().equals(oldBookId)) {
            bookOwnershipGuard.requireOwned(req.book_id());
            tx.setBookId(req.book_id());
        }

        applyMutableFields(
                tx,
                req.amount(),
                req.type(),
                req.account_id(),
                req.to_account_id(),
                req.category_id(),
                req.remark(),
                req.trans_time());
        updateById(tx);

        // 跨账本或跨月份修改时，按账本版本号 O(1) 失效新旧账本缓存
        evictTransactionCache(oldBookId);
        if (!tx.getBookId().equals(oldBookId)) {
            evictTransactionCache(tx.getBookId());
        }

        log.info("更新交易 userId={} bookId={} txId={}", AuthUtils.getCurrentUserId(), tx.getBookId(), id);
        return TransactionResponse.from(tx);
    }

    @Override
    @Transactional
    public void delete(Long id) {
        Transaction tx = getById(id);
        if (tx == null) {
            throw new BizException("交易不存在");
        }
        bookOwnershipGuard.requireOwned(tx.getBookId());
        removeById(id);
        evictTransactionCache(tx.getBookId());
        log.info("删除交易 userId={} bookId={} txId={}", AuthUtils.getCurrentUserId(), tx.getBookId(), id);
    }

    @Override
    @Transactional
    public Map<String, Object> createBatch(BatchCreateRequest body) {
        if (body.items() == null || body.items().isEmpty()) {
            throw new BizException("items 不能为空");
        }
        Set<Long> bookIds = new HashSet<>();
        for (TransactionRequest item : body.items()) {
            validateAmountAndType(item.amount(), item.type());
            bookIds.add(item.book_id());
        }
        // O(1) 一次性校验全部涉及账本归属，消除原循环内 N 次 DB 查询
        bookOwnershipGuard.requireAllOwned(bookIds);

        List<Transaction> txs = new ArrayList<>(body.items().size());
        for (TransactionRequest params : body.items()) {
            txs.add(toEntity(params));
        }
        saveBatch(txs);
        cacheVersionService.bumpAll(AuthUtils.getCurrentUserId(), bookIds);

        List<TransactionResponse> list =
                txs.stream().map(TransactionResponse::from).toList();
        return Map.of("list", list, "count", list.size());
    }

    @Override
    @Transactional
    public Map<String, Object> updateBatch(BatchUpdateRequest body) {
        if (body.items() == null || body.items().isEmpty()) {
            throw new BizException("items 不能为空");
        }
        Set<Long> ownedBookIds = bookOwnershipGuard.getOwnedBookIds();
        if (ownedBookIds.isEmpty()) {
            throw new BizException("无权访问该账本");
        }

        // 去重保留同 ID 最后一条修改，并校验目标账本归属
        Map<Long, BatchUpdateRequest.BatchUpdateItem> itemById = new LinkedHashMap<>();
        for (BatchUpdateRequest.BatchUpdateItem item : body.items()) {
            if (item.book_id() != null && !ownedBookIds.contains(item.book_id())) {
                throw new BizException("无权访问该账本");
            }
            itemById.put(item.id(), item);
        }

        List<Transaction> existingList = baseMapper.selectBatchIds(itemById.keySet());
        Map<Long, Transaction> existingMap = existingList == null
                ? Map.of()
                : existingList.stream().collect(Collectors.toMap(Transaction::getId, Function.identity(), (a, b) -> a));

        List<Transaction> toUpdate = new ArrayList<>(itemById.size());
        List<Long> notFoundIds = new ArrayList<>();
        Set<Long> affectedBookIds = new HashSet<>();

        for (var entry : itemById.entrySet()) {
            Long id = entry.getKey();
            BatchUpdateRequest.BatchUpdateItem item = entry.getValue();
            Transaction tx = existingMap.get(id);
            if (tx == null) {
                notFoundIds.add(id);
                continue;
            }
            if (!ownedBookIds.contains(tx.getBookId())) {
                throw new BizException("无权访问该账本");
            }

            affectedBookIds.add(tx.getBookId());
            if (item.book_id() != null && !item.book_id().equals(tx.getBookId())) {
                tx.setBookId(item.book_id());
                affectedBookIds.add(item.book_id());
            }
            applyMutableFields(
                    tx,
                    item.amount(),
                    item.type(),
                    item.account_id(),
                    item.to_account_id(),
                    item.category_id(),
                    item.remark(),
                    item.trans_time());
            toUpdate.add(tx);
        }

        if (!toUpdate.isEmpty()) {
            updateBatchById(toUpdate);
            cacheVersionService.bumpAll(AuthUtils.getCurrentUserId(), affectedBookIds);
        }

        List<TransactionResponse> updated =
                toUpdate.stream().map(TransactionResponse::from).toList();
        log.info(
                "批量更新交易 userId={} requested={} updated={} notFound={}",
                AuthUtils.getCurrentUserId(),
                itemById.size(),
                updated.size(),
                notFoundIds.size());
        return Map.of("list", updated, "count", updated.size(), "notFoundIds", notFoundIds);
    }

    @Override
    @Transactional
    public int batchDelete(BatchDeleteRequest body) {
        if (body.ids() == null || body.ids().isEmpty()) {
            throw new BizException("ids 不能为空");
        }
        Set<Long> ownedBookIds = bookOwnershipGuard.getOwnedBookIds();
        if (ownedBookIds.isEmpty()) {
            throw new BizException("无权操作");
        }

        // 仅投影查询 bookId 并限定归属账本，避免 SELECT * 扫描跨租户记录
        List<Transaction> ownedTxs = lambdaQuery()
                .select(Transaction::getBookId)
                .in(Transaction::getId, body.ids())
                .in(Transaction::getBookId, ownedBookIds)
                .list();

        Set<Long> affectedBookIds = ownedTxs == null
                ? Set.of()
                : ownedTxs.stream().map(Transaction::getBookId).collect(Collectors.toSet());

        UpdateWrapper<Transaction> wrapper = new UpdateWrapper<>();
        wrapper.in("id", body.ids())
                .in("book_id", ownedBookIds)
                .set("deleted", 1)
                .set("updated_at", LocalDateTime.now());
        int actualDeleted = baseMapper.update(null, wrapper);

        cacheVersionService.bumpAll(AuthUtils.getCurrentUserId(), affectedBookIds);
        log.info(
                "批量删除交易 userId={} requested={} deleted={}",
                AuthUtils.getCurrentUserId(),
                body.ids().size(),
                actualDeleted);
        return actualDeleted;
    }

    @Override
    public TransactionListResponse list(Long bookId, String month, Integer page, Integer size) {
        if (month == null || !month.matches("^\\d{4}-(0[1-9]|1[0-2])$")) {
            throw new BizException("月份格式不正确，应为 YYYY-MM");
        }
        bookOwnershipGuard.requireOwned(bookId);

        int safePage = page == null || page < 1 ? 1 : page;
        int safeSize = size == null || size < 1 ? 50 : Math.min(size, 2000);

        Long userId = AuthUtils.getCurrentUserId();
        long version = cacheVersionService.getVersion(userId, bookId);
        // 缓存 key 含版本号与 size：O(1) 精确失效且避免不同 page size 串读；Redis 异常自动 fail-open 回源 MySQL
        String cacheKey = userId + "::" + bookId + "::v" + version + "::" + month + "::" + safePage + "::" + safeSize;
        TransactionListResponse cached =
                SafeCacheOps.get(cacheManager, TX_CACHE_NAME, cacheKey, TransactionListResponse.class);
        if (cached != null) {
            return cached;
        }

        LocalDateTime monthStart = LocalDateTime.parse(month + "-01T00:00:00");
        LocalDateTime monthEnd = monthStart.plusMonths(1);

        Page<Transaction> pageObj = new Page<>(safePage, safeSize);
        var result = lambdaQuery()
                .eq(Transaction::getBookId, bookId)
                .ge(Transaction::getTransTime, monthStart)
                .lt(Transaction::getTransTime, monthEnd)
                .orderByDesc(Transaction::getTransTime)
                .page(pageObj);

        List<TransactionResponse> list =
                result.getRecords().stream().map(TransactionResponse::from).toList();
        TransactionListResponse response = new TransactionListResponse(list, (int) result.getTotal());
        SafeCacheOps.put(cacheManager, TX_CACHE_NAME, cacheKey, response);
        return response;
    }

    @Override
    public TransactionListResponse search(
            Long bookId,
            String keyword,
            Integer type,
            Long categoryId,
            Integer amountMin,
            Integer amountMax,
            String dateFrom,
            String dateTo,
            Integer page,
            Integer size) {
        Collection<Long> bookIds;
        if (bookId != null) {
            bookOwnershipGuard.requireOwned(bookId);
            bookIds = List.of(bookId);
        } else {
            bookIds = bookOwnershipGuard.getOwnedBookIds();
            if (bookIds.isEmpty()) {
                throw new BizException("暂无账本");
            }
        }

        int safePage = page == null || page < 1 ? 1 : page;
        int safeSize = size == null || size < 1 ? 50 : Math.min(size, 2000);
        Page<Transaction> pageObj = new Page<>(safePage, safeSize);
        LambdaQueryWrapper<Transaction> wrapper = new LambdaQueryWrapper<>();
        wrapper.in(Transaction::getBookId, bookIds);

        if (keyword != null && !keyword.isBlank()) {
            wrapper.like(Transaction::getRemark, keyword.trim());
        }
        if (type != null) {
            wrapper.eq(Transaction::getType, type);
        }
        if (categoryId != null) {
            if (categoryId == 0L) {
                wrapper.and(w -> w.isNull(Transaction::getCategoryId).or().eq(Transaction::getCategoryId, 0L));
            } else {
                wrapper.eq(Transaction::getCategoryId, categoryId);
            }
        }
        if (amountMin != null) {
            wrapper.ge(Transaction::getAmount, amountMin);
        }
        if (amountMax != null) {
            wrapper.le(Transaction::getAmount, amountMax);
        }
        if (dateFrom != null && !dateFrom.isBlank()) {
            wrapper.ge(Transaction::getTransTime, parseDateBoundary(dateFrom, true));
        } else {
            wrapper.ge(
                    Transaction::getTransTime,
                    LocalDateTime.now()
                            .withDayOfMonth(1)
                            .withHour(0)
                            .withMinute(0)
                            .withSecond(0));
        }
        if (dateTo != null && !dateTo.isBlank()) {
            wrapper.le(Transaction::getTransTime, parseDateBoundary(dateTo, false));
        }

        wrapper.orderByDesc(Transaction::getTransTime);
        var result = page(pageObj, wrapper);
        List<TransactionResponse> list =
                result.getRecords().stream().map(TransactionResponse::from).toList();
        return new TransactionListResponse(list, (int) result.getTotal());
    }

    @Override
    public void exportTransactions(
            Long bookId, String month, String year, String format, HttpServletResponse response) {
        importExportService.exportTransactions(bookId, month, year, format, response);
    }

    @Override
    @Transactional
    public Map<String, Object> importTransactions(Long bookId, MultipartFile file, String format) {
        return importExportService.importTransactions(bookId, file, format, this::saveBatch);
    }

    @Override
    public void downloadTemplate(String format, HttpServletResponse response) {
        importExportService.downloadTemplate(format, response);
    }

    private void evictTransactionCache(Long bookId) {
        cacheVersionService.bump(AuthUtils.getCurrentUserId(), bookId);
    }

    private void validateAmountAndType(Integer amount, Integer type) {
        if (amount == null || amount <= 0) {
            throw new BizException("交易金额必须大于0");
        }
        if (type == null || (type != 0 && type != 1 && type != 2)) {
            throw new BizException("无效的交易类型");
        }
    }

    private void applyMutableFields(
            Transaction tx,
            Integer amount,
            Integer type,
            Long accountId,
            Long toAccountId,
            Long categoryId,
            String remark,
            String transTime) {
        if (amount != null) {
            if (amount <= 0) {
                throw new BizException("交易金额必须大于0");
            }
            tx.setAmount(amount);
        }
        if (type != null) {
            if (type != 0 && type != 1 && type != 2) {
                throw new BizException("无效的交易类型");
            }
            tx.setType(type);
        }
        if (accountId != null) {
            tx.setAccountId(accountId);
        }
        tx.setToAccountId(toAccountId);
        if (categoryId != null) {
            tx.setCategoryId(categoryId);
        }
        if (remark != null) {
            tx.setRemark(SanitizeUtils.escapeHtml(remark));
        }
        if (transTime != null && !transTime.isBlank()) {
            tx.setTransTime(parseTransTimeOrThrow(transTime));
        }
    }

    private Transaction toEntity(TransactionRequest req) {
        if (req.amount() == null || req.amount() <= 0) {
            throw new BizException("交易金额必须大于0");
        }
        Transaction tx = new Transaction();
        tx.setBookId(req.book_id());
        tx.setType(req.type());
        tx.setAmount(req.amount());
        tx.setAccountId(req.account_id());
        tx.setToAccountId(req.to_account_id());
        tx.setCategoryId(req.category_id());
        tx.setRemark(req.remark() != null ? SanitizeUtils.escapeHtml(req.remark()) : "");
        tx.setTransTime(
                req.trans_time() != null && !req.trans_time().isBlank()
                        ? parseTransTimeOrThrow(req.trans_time())
                        : LocalDateTime.now());
        return tx;
    }

    private LocalDateTime parseTransTimeOrThrow(String raw) {
        try {
            return TransTimeParser.parse(raw);
        } catch (Exception e) {
            throw new BizException("交易时间格式不正确");
        }
    }

    private LocalDateTime parseDateBoundary(String raw, boolean startOfDay) {
        String trimmed = raw.trim();
        try {
            return LocalDateTime.parse(trimmed + (startOfDay ? "T00:00:00" : "T23:59:59"));
        } catch (Exception e) {
            throw new BizException("日期格式不正确，应为 YYYY-MM-DD");
        }
    }
}
