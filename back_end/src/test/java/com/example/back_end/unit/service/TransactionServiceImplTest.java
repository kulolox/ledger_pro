package com.example.back_end.unit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.back_end.common.BizException;
import com.example.back_end.dto.request.BatchCreateRequest;
import com.example.back_end.dto.request.BatchDeleteRequest;
import com.example.back_end.dto.request.BatchUpdateRequest;
import com.example.back_end.dto.request.TransactionRequest;
import com.example.back_end.dto.response.TransactionResponse;
import com.example.back_end.entity.AccountBook;
import com.example.back_end.entity.Transaction;
import com.example.back_end.mapper.AccountBookMapper;
import com.example.back_end.mapper.TransactionMapper;
import com.example.back_end.service.BookCacheVersionService;
import com.example.back_end.service.BookOwnershipGuard;
import com.example.back_end.service.impl.TransactionImportExportService;
import com.example.back_end.service.impl.TransactionServiceImpl;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.CacheManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("TransactionServiceImpl Unit Tests")
class TransactionServiceImplTest {

    @Mock
    TransactionMapper transactionMapper;

    @Mock
    AccountBookMapper accountBookMapper;

    @Mock
    CacheManager cacheManager;

    @Mock
    TransactionImportExportService importExportService;

    BookOwnershipGuard bookOwnershipGuard;
    BookCacheVersionService cacheVersionService;
    TransactionServiceImpl service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Transaction.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), AccountBook.class);

        bookOwnershipGuard = new BookOwnershipGuard(accountBookMapper, null);
        cacheVersionService = new BookCacheVersionService();
        service =
                new TransactionServiceImpl(bookOwnershipGuard, cacheVersionService, cacheManager, importExportService);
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

    private void stubOwnedBooks(Long... ids) {
        List<AccountBook> books = List.of(ids).stream()
                .map(id -> {
                    AccountBook b = new AccountBook();
                    b.setId(id);
                    b.setOwnerId(1L);
                    return b;
                })
                .toList();
        when(accountBookMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(books);
    }

    @Test
    @DisplayName("create: 金额小于等于0抛出异常")
    void create_invalidAmount_throwsException() {
        TransactionRequest req = new TransactionRequest(100L, 0, 0, 1L, null, 2L, "备注", "2026-07-23 10:00:00");
        BizException ex = assertThrows(BizException.class, () -> service.create(req));
        assertEquals("交易金额必须大于0", ex.getMessage());

        TransactionRequest req2 = new TransactionRequest(100L, 0, -500, 1L, null, 2L, "备注", "2026-07-23 10:00:00");
        BizException ex2 = assertThrows(BizException.class, () -> service.create(req2));
        assertEquals("交易金额必须大于0", ex2.getMessage());
    }

    @Test
    @DisplayName("create: 交易类型非法抛出异常")
    void create_invalidType_throwsException() {
        TransactionRequest req = new TransactionRequest(100L, 99, 1000, 1L, null, 2L, "备注", "2026-07-23 10:00:00");
        BizException ex = assertThrows(BizException.class, () -> service.create(req));
        assertEquals("无效的交易类型", ex.getMessage());
    }

    @Test
    @DisplayName("create: 账本不属于当前用户抛出异常")
    void create_notOwner_throwsException() {
        stubOwnedBooks();
        TransactionRequest req = new TransactionRequest(100L, 0, 1000, 1L, null, 2L, "备注", "2026-07-23 10:00:00");
        BizException ex = assertThrows(BizException.class, () -> service.create(req));
        assertEquals("无权访问该账本", ex.getMessage());
    }

    @Test
    @DisplayName("create: 成功记账并转义XSS并递增账本缓存版本号")
    void create_success() {
        stubOwnedBooks(100L);
        long vBefore = cacheVersionService.getVersion(1L, 100L);

        when(transactionMapper.insert(any(Transaction.class))).thenAnswer(inv -> {
            Transaction tx = inv.getArgument(0);
            tx.setId(501L);
            return 1;
        });

        TransactionRequest req =
                new TransactionRequest(100L, 0, 2550, 1L, null, 2L, "<script>午餐</script>", "2026-07-23 12:30:00");
        TransactionResponse res = service.create(req);

        assertNotNull(res);
        assertEquals(501L, res.id());
        assertEquals(2550, res.amount());
        assertTrue(res.remark().contains("&lt;script&gt;"));
        assertEquals(vBefore + 1, cacheVersionService.getVersion(1L, 100L));
    }

    @Test
    @DisplayName("createBatch: 100 条流水仅查 1 次账本归属（消除 N+1）并 O(1) 递增缓存版本")
    void createBatch_singleOwnershipQueryFor100Items() {
        stubOwnedBooks(100L);
        TransactionServiceImpl spyService = spy(service);
        doReturn(true).when(spyService).saveBatch(anyList());

        List<TransactionRequest> items = IntStream.range(0, 100)
                .mapToObj(i -> new TransactionRequest(100L, 0, 100 + i, 1L, null, 2L, "批量" + i, "2026-07-23 12:00:00"))
                .toList();

        long vBefore = cacheVersionService.getVersion(1L, 100L);
        Map<String, Object> res = spyService.createBatch(new BatchCreateRequest(items));

        assertEquals(100, res.get("count"));
        verify(accountBookMapper, times(1)).selectList(any(LambdaQueryWrapper.class));
        assertEquals(vBefore + 1, cacheVersionService.getVersion(1L, 100L));
    }

    @Test
    @DisplayName("updateBatch: 单次批查 + 单次批写，正确处理跨账本与 notFoundIds")
    void updateBatch_batchesUpdatesAndReportsNotFound() {
        stubOwnedBooks(100L, 101L);
        TransactionServiceImpl spyService = spy(service);
        doReturn(true).when(spyService).updateBatchById(anyList());

        Transaction tx1 = new Transaction();
        tx1.setId(10L);
        tx1.setBookId(100L);
        tx1.setAmount(500);
        tx1.setType(0);
        tx1.setTransTime(LocalDateTime.of(2026, 7, 1, 10, 0));

        when(transactionMapper.selectBatchIds(anyCollection())).thenReturn(List.of(tx1));

        BatchUpdateRequest req = new BatchUpdateRequest(List.of(
                new BatchUpdateRequest.BatchUpdateItem(10L, 101L, 0, 888, 1L, null, 2L, "改后", "2026-07-02 10:00:00"),
                new BatchUpdateRequest.BatchUpdateItem(999L, 100L, 0, 300, 1L, null, 2L, "已删", "2026-07-02 10:00:00")));

        long v100 = cacheVersionService.getVersion(1L, 100L);
        long v101 = cacheVersionService.getVersion(1L, 101L);
        Map<String, Object> res = spyService.updateBatch(req);

        assertEquals(1, res.get("count"));
        assertEquals(List.of(999L), res.get("notFoundIds"));
        verify(spyService, times(1)).updateBatchById(anyList());
        assertEquals(v100 + 1, cacheVersionService.getVersion(1L, 100L));
        assertEquals(v101 + 1, cacheVersionService.getVersion(1L, 101L));
    }

    @Test
    @DisplayName("update: 越权防御(IDOR) - 用户试图修改非自身账本的流水应被拦截")
    void update_idorAttack_forbidden() {
        Transaction victimTx = new Transaction();
        victimTx.setId(999L);
        victimTx.setBookId(200L);
        victimTx.setAmount(1000);
        when(transactionMapper.selectById(999L)).thenReturn(victimTx);

        stubOwnedBooks(100L);

        TransactionRequest req = new TransactionRequest(100L, 0, 2000, 1L, null, 2L, "篡改", "2026-07-23 12:00:00");

        BizException ex = assertThrows(BizException.class, () -> service.update(999L, req));
        assertEquals("无权访问该账本", ex.getMessage());
        verify(transactionMapper, never()).updateById(any(Transaction.class));
    }

    @Test
    @DisplayName("delete: 成功软删除流水并递增缓存版本号")
    void delete_success() {
        stubOwnedBooks(100L);
        long vBefore = cacheVersionService.getVersion(1L, 100L);

        Transaction tx = new Transaction();
        tx.setId(123L);
        tx.setBookId(100L);
        tx.setDeleted(0);
        tx.setTransTime(LocalDateTime.of(2026, 7, 10, 8, 0));
        when(transactionMapper.selectById(123L)).thenReturn(tx);

        service.delete(123L);

        verify(transactionMapper).deleteById(123L);
        assertEquals(vBefore + 1, cacheVersionService.getVersion(1L, 100L));
    }

    @Test
    @DisplayName("batchDelete: 空ids抛出异常")
    void batchDelete_emptyIds_throwsException() {
        BatchDeleteRequest req = new BatchDeleteRequest(List.of());
        BizException ex = assertThrows(BizException.class, () -> service.batchDelete(req));
        assertEquals("ids 不能为空", ex.getMessage());
    }

    @Test
    @DisplayName("batchDelete: 仅软删除属于当前用户账本的记录并 O(1) 失效缓存")
    void batchDelete_onlyDeletesOwned() {
        stubOwnedBooks(100L);
        long vBefore = cacheVersionService.getVersion(1L, 100L);

        Transaction tx1 = new Transaction();
        tx1.setBookId(100L);
        when(transactionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(tx1));
        when(transactionMapper.update(isNull(), any(UpdateWrapper.class))).thenReturn(1);

        BatchDeleteRequest req = new BatchDeleteRequest(List.of(1L, 2L));
        int deleted = service.batchDelete(req);

        assertEquals(1, deleted);
        assertEquals(vBefore + 1, cacheVersionService.getVersion(1L, 100L));
    }

    @Test
    @DisplayName("list: Redis 缓存故障或不可达时自动 fail-open 回源数据库，绝不返回 400 请求处理异常")
    void list_whenCacheFails_degradesGracefullyToDb() {
        stubOwnedBooks(100L);
        when(cacheManager.getCache("transactions")).thenThrow(new RuntimeException("Unable to connect to redis:6379"));

        com.baomidou.mybatisplus.extension.plugins.pagination.Page<Transaction> mockPage =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 999);
        Transaction tx = new Transaction();
        tx.setId(9001L);
        tx.setBookId(100L);
        tx.setType(0);
        tx.setAmount(1200);
        tx.setTransTime(LocalDateTime.of(2026, 12, 28, 12, 0));
        mockPage.setRecords(List.of(tx));
        mockPage.setTotal(1);
        when(transactionMapper.selectPage(any(), any())).thenReturn(mockPage);

        var res = service.list(100L, "2026-12", 1, 999);
        assertNotNull(res);
        assertEquals(1, res.total());
        assertEquals(9001L, res.list().get(0).id());
    }

    @Test
    @DisplayName("create: 支持非补零日期格式 (如 2026-11-1 12:30:00)")
    void create_singleDigitMonthOrDay_success() {
        stubOwnedBooks(100L);
        when(transactionMapper.insert(any(Transaction.class))).thenAnswer(inv -> {
            Transaction tx = inv.getArgument(0);
            tx.setId(601L);
            return 1;
        });

        TransactionRequest req = new TransactionRequest(100L, 0, 2550, 1L, null, 2L, "午餐", "2026-11-1 12:30:00");
        TransactionResponse res = service.create(req);

        assertNotNull(res);
        assertEquals(601L, res.id());
        assertTrue(res.trans_time().startsWith("2026-11-01T12:30"));
    }
}
