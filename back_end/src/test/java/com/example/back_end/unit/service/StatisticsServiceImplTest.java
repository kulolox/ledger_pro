package com.example.back_end.unit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.back_end.common.BizException;
import com.example.back_end.config.BoundedTtlCache;
import com.example.back_end.dto.response.StatisticsResponse;
import com.example.back_end.dto.response.TrendResponse;
import com.example.back_end.entity.AccountBook;
import com.example.back_end.entity.Transaction;
import com.example.back_end.mapper.AccountBookMapper;
import com.example.back_end.mapper.TransactionMapper;
import com.example.back_end.service.BookCacheVersionService;
import com.example.back_end.service.BookOwnershipGuard;
import com.example.back_end.service.impl.StatisticsServiceImpl;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Collections;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("StatisticsServiceImpl Unit Tests")
class StatisticsServiceImplTest {

    @Mock
    TransactionMapper transactionMapper;

    @Mock
    AccountBookMapper accountBookMapper;

    BookOwnershipGuard bookOwnershipGuard;
    BookCacheVersionService cacheVersionService;
    SimpleCacheManager cacheManager;
    StatisticsServiceImpl service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), AccountBook.class);

        cacheManager = new SimpleCacheManager();
        cacheManager.setCaches(List.of(
                new BoundedTtlCache("statistics", Duration.ofMinutes(30), 100),
                new BoundedTtlCache("ownedBooks", Duration.ofMinutes(30), 100)));
        cacheManager.initializeCaches();

        bookOwnershipGuard = new BookOwnershipGuard(accountBookMapper, cacheManager);
        cacheVersionService = new BookCacheVersionService();
        service = new StatisticsServiceImpl(bookOwnershipGuard, cacheVersionService, cacheManager);
        ReflectionTestUtils.setField(service, "baseMapper", transactionMapper);
        ReflectionTestUtils.setField(service, "entityClass", Transaction.class);

        SecurityContextHolder.getContext().setAuthentication(new Authentication() {
            @Override
            public String getName() {
                return "1";
            }

            @Override
            public Object getPrincipal() {
                return 1L;
            }

            @Override
            public Object getCredentials() {
                return null;
            }

            @Override
            public Object getDetails() {
                return null;
            }

            @Override
            public boolean isAuthenticated() {
                return true;
            }

            @Override
            public void setAuthenticated(boolean b) {}

            @Override
            public java.util.Collection<? extends org.springframework.security.core.GrantedAuthority> getAuthorities() {
                return List.of();
            }
        });
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void stubOwnedBook(Long bookId) {
        AccountBook book = new AccountBook();
        book.setId(bookId);
        book.setOwnerId(1L);
        when(accountBookMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(book));
    }

    @Test
    @DisplayName("monthly: 月份格式不正确时抛出异常")
    void monthly_invalidMonthFormat_throwsException() {
        BizException ex = assertThrows(BizException.class, () -> service.monthly(100L, "2026-7"));
        assertEquals("月份格式不正确，应为 YYYY-MM", ex.getMessage());

        BizException ex2 = assertThrows(BizException.class, () -> service.monthly(100L, null));
        assertEquals("月份格式不正确，应为 YYYY-MM", ex2.getMessage());
    }

    @Test
    @DisplayName("monthly: 账本不存在或无权访问时抛出异常")
    void monthly_unauthorizedBook_throwsException() {
        when(accountBookMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        BizException ex = assertThrows(BizException.class, () -> service.monthly(100L, "2026-07"));
        assertEquals("无权访问该账本", ex.getMessage());
    }

    @Test
    @DisplayName("monthly: 正常分类聚合统计，并命中版本号缓存；版本递增后自动失效")
    void monthly_successAndVersionedCache() {
        stubOwnedBook(100L);

        var expenseRow = new TransactionMapper.CategoryTypeSumRow(0, 10L, 3500L, 2L);
        var incomeRow = new TransactionMapper.CategoryTypeSumRow(1, 20L, 10000L, 1L);

        when(transactionMapper.sumByCategoryAndType(eq(100L), any(LocalDateTime.class), any(LocalDateTime.class)))
                .thenReturn(List.of(expenseRow, incomeRow));

        StatisticsResponse res1 = service.monthly(100L, "2026-07");
        StatisticsResponse res2 = service.monthly(100L, "2026-07");

        assertNotNull(res1);
        assertEquals(3500L, res1.total_expense());
        assertEquals(10000L, res1.total_income());
        assertEquals(1, res1.expense_by_category().size());
        assertEquals(10L, res1.expense_by_category().get(0).category_id());
        assertEquals(1, res1.income_by_category().size());
        assertEquals(20L, res1.income_by_category().get(0).category_id());
        assertEquals(res1, res2);

        // 连续两次调用仅查 1 次 DB（且账本归属校验也被缓存，仅查 1 次）
        verify(transactionMapper, times(1)).sumByCategoryAndType(eq(100L), any(), any());
        verify(accountBookMapper, times(1)).selectList(any(LambdaQueryWrapper.class));

        // 写操作递增账本版本后，下一次统计自动回源刷新
        cacheVersionService.bump(1L, 100L);
        service.monthly(100L, "2026-07");
        verify(transactionMapper, times(2)).sumByCategoryAndType(eq(100L), any(), any());
    }

    @Test
    @DisplayName("monthly: 无数据时正确返回全0统计")
    void monthly_emptyData_returnsZeros() {
        stubOwnedBook(100L);
        when(transactionMapper.sumByCategoryAndType(eq(100L), any(LocalDateTime.class), any(LocalDateTime.class)))
                .thenReturn(Collections.emptyList());

        StatisticsResponse res = service.monthly(100L, "2026-07");
        assertNotNull(res);
        assertEquals(0L, res.total_expense());
        assertEquals(0L, res.total_income());
        assertTrue(res.expense_by_category().isEmpty());
        assertTrue(res.income_by_category().isEmpty());
    }

    @Test
    @DisplayName("yearly: 年份格式不正确时抛出异常")
    void yearly_invalidYearFormat_throwsException() {
        BizException ex = assertThrows(BizException.class, () -> service.yearly(100L, "26"));
        assertEquals("年份格式不正确，应为 YYYY", ex.getMessage());

        BizException ex2 = assertThrows(BizException.class, () -> service.yearly(100L, null));
        assertEquals("年份格式不正确，应为 YYYY", ex2.getMessage());
    }

    @Test
    @DisplayName("yearly: 正常按年分类聚合统计")
    void yearly_success() {
        stubOwnedBook(100L);
        var expenseRow = new TransactionMapper.CategoryTypeSumRow(0, 10L, 50000L, 15L);
        var incomeRow = new TransactionMapper.CategoryTypeSumRow(1, 20L, 120000L, 12L);

        when(transactionMapper.sumByCategoryAndType(eq(100L), any(LocalDateTime.class), any(LocalDateTime.class)))
                .thenReturn(List.of(expenseRow, incomeRow));

        StatisticsResponse res = service.yearly(100L, "2026");
        assertNotNull(res);
        assertEquals(50000L, res.total_expense());
        assertEquals(120000L, res.total_income());
        assertEquals(1, res.expense_by_category().size());
        assertEquals(10L, res.expense_by_category().get(0).category_id());
        assertEquals(15L, res.expense_by_category().get(0).count());
        assertEquals(1, res.income_by_category().size());
        assertEquals(20L, res.income_by_category().get(0).category_id());
    }

    @Test
    @DisplayName("trend: 正确生成连续月份趋势数据")
    void trend_success() {
        stubOwnedBook(100L);
        String currentYm = YearMonth.now().toString();
        var row = new TransactionMapper.MonthlyTypeSumRow(currentYm, 0, 5000L);

        when(transactionMapper.sumByMonthAndType(eq(100L), any(LocalDateTime.class), any(LocalDateTime.class)))
                .thenReturn(List.of(row));

        TrendResponse res = service.trend(100L, 6);
        assertNotNull(res);
        assertEquals(6, res.months().size());
        assertEquals(6, res.expense().size());
        assertEquals(6, res.income().size());
        assertEquals(5000L, res.expense().get(5));
        assertEquals(0L, res.income().get(5));
    }
}
