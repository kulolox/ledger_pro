package com.example.back_end.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.back_end.common.BizException;
import com.example.back_end.dto.response.StatisticsResponse;
import com.example.back_end.dto.response.TrendResponse;
import com.example.back_end.entity.Transaction;
import com.example.back_end.mapper.TransactionMapper;
import com.example.back_end.service.BookCacheVersionService;
import com.example.back_end.service.BookOwnershipGuard;
import com.example.back_end.service.IStatisticsService;
import com.example.back_end.utils.AuthUtils;
import com.example.back_end.utils.SafeCacheOps;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;

@Service
public class StatisticsServiceImpl extends ServiceImpl<TransactionMapper, Transaction> implements IStatisticsService {

    private static final String STATS_CACHE_NAME = "statistics";

    private final BookOwnershipGuard bookOwnershipGuard;
    private final BookCacheVersionService cacheVersionService;
    private final CacheManager cacheManager;

    @Autowired
    public StatisticsServiceImpl(
            BookOwnershipGuard bookOwnershipGuard,
            BookCacheVersionService cacheVersionService,
            @Autowired(required = false) CacheManager cacheManager) {
        this.bookOwnershipGuard = bookOwnershipGuard;
        this.cacheVersionService = cacheVersionService;
        this.cacheManager = cacheManager;
    }

    @Override
    public StatisticsResponse monthly(Long bookId, String month) {
        if (month == null || !month.matches("^\\d{4}-(0[1-9]|1[0-2])$")) {
            throw new BizException("月份格式不正确，应为 YYYY-MM");
        }
        bookOwnershipGuard.requireOwned(bookId);
        return getOrCompute(bookId, "monthly::" + month, StatisticsResponse.class, () -> {
            LocalDateTime monthStart = LocalDateTime.parse(month + "-01T00:00:00");
            return getStatisticsByRange(bookId, monthStart, monthStart.plusMonths(1));
        });
    }

    @Override
    public StatisticsResponse yearly(Long bookId, String year) {
        if (year == null || !year.matches("^\\d{4}$")) {
            throw new BizException("年份格式不正确，应为 YYYY");
        }
        bookOwnershipGuard.requireOwned(bookId);
        return getOrCompute(bookId, "yearly::" + year, StatisticsResponse.class, () -> {
            LocalDateTime yearStart = LocalDateTime.parse(year + "-01-01T00:00:00");
            return getStatisticsByRange(bookId, yearStart, yearStart.plusYears(1));
        });
    }

    @Override
    public TrendResponse trend(Long bookId, int months) {
        bookOwnershipGuard.requireOwned(bookId);
        int safeMonths = months <= 0 ? 6 : Math.min(months, 36);
        YearMonth current = YearMonth.now();
        String suffix = "trend::" + current + "::" + safeMonths;

        return getOrCompute(bookId, suffix, TrendResponse.class, () -> {
            LocalDateTime start = current.minusMonths(safeMonths - 1L).atDay(1).atStartOfDay();
            LocalDateTime end = current.plusMonths(1).atDay(1).atStartOfDay();

            Map<String, Long> expenseByMonth = new HashMap<>();
            Map<String, Long> incomeByMonth = new HashMap<>();
            for (TransactionMapper.MonthlyTypeSumRow row : baseMapper.sumByMonthAndType(bookId, start, end)) {
                long total = row.total() != null ? row.total() : 0L;
                if (Integer.valueOf(0).equals(row.type())) {
                    expenseByMonth.put(row.ym(), total);
                } else if (Integer.valueOf(1).equals(row.type())) {
                    incomeByMonth.put(row.ym(), total);
                }
            }

            List<String> monthLabels = new ArrayList<>(safeMonths);
            List<Long> expenseList = new ArrayList<>(safeMonths);
            List<Long> incomeList = new ArrayList<>(safeMonths);
            for (int i = safeMonths - 1; i >= 0; i--) {
                String label = current.minusMonths(i).toString();
                monthLabels.add(label);
                expenseList.add(expenseByMonth.getOrDefault(label, 0L));
                incomeList.add(incomeByMonth.getOrDefault(label, 0L));
            }
            return new TrendResponse(monthLabels, expenseList, incomeList);
        });
    }

    private StatisticsResponse getStatisticsByRange(Long bookId, LocalDateTime start, LocalDateTime end) {
        List<TransactionMapper.CategoryTypeSumRow> rows = baseMapper.sumByCategoryAndType(bookId, start, end);

        List<StatisticsResponse.CategoryStatItem> expenseItems = new ArrayList<>();
        List<StatisticsResponse.CategoryStatItem> incomeItems = new ArrayList<>();
        long totalExpense = 0;
        long totalIncome = 0;

        for (TransactionMapper.CategoryTypeSumRow row : rows) {
            int type = row.type() != null ? row.type() : 0;
            long categoryId = row.categoryId() != null ? row.categoryId() : 0L;
            long total = row.total() != null ? row.total() : 0L;
            long count = row.count() != null ? row.count() : 0L;

            StatisticsResponse.CategoryStatItem item =
                    new StatisticsResponse.CategoryStatItem(categoryId, total, count);
            if (type == 0) {
                totalExpense += total;
                expenseItems.add(item);
            } else if (type == 1) {
                totalIncome += total;
                incomeItems.add(item);
            }
        }

        return new StatisticsResponse(totalExpense, totalIncome, expenseItems, incomeItems);
    }

    private <T> T getOrCompute(Long bookId, String suffix, Class<T> type, Supplier<T> loader) {
        if (cacheManager == null) {
            return loader.get();
        }
        Long userId = AuthUtils.getCurrentUserId();
        long version = cacheVersionService.getVersion(userId, bookId);
        String key = userId + "::" + bookId + "::v" + version + "::" + suffix;
        T cached = SafeCacheOps.get(cacheManager, STATS_CACHE_NAME, key, type);
        if (cached != null) {
            return cached;
        }
        T computed = loader.get();
        SafeCacheOps.put(cacheManager, STATS_CACHE_NAME, key, computed);
        return computed;
    }
}
