package com.example.back_end.unit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.back_end.common.BizException;
import com.example.back_end.config.JacksonConfig;
import com.example.back_end.dto.response.CategoryResponse;
import com.example.back_end.entity.Account;
import com.example.back_end.entity.AccountBook;
import com.example.back_end.entity.Transaction;
import com.example.back_end.mapper.AccountBookMapper;
import com.example.back_end.mapper.AccountMapper;
import com.example.back_end.mapper.TransactionMapper;
import com.example.back_end.service.BookCacheVersionService;
import com.example.back_end.service.BookOwnershipGuard;
import com.example.back_end.service.IUserCategoryService;
import com.example.back_end.service.impl.TransactionImportExportService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
@DisplayName("TransactionImportExportService Unit Tests")
class TransactionImportExportServiceTest {

    @Mock
    TransactionMapper transactionMapper;

    @Mock
    AccountMapper accountMapper;

    @Mock
    AccountBookMapper accountBookMapper;

    @Mock
    IUserCategoryService userCategoryService;

    BookOwnershipGuard bookOwnershipGuard;
    BookCacheVersionService cacheVersionService;
    ObjectMapper objectMapper;
    TransactionImportExportService service;

    private static final Long USER_ID = 1001L;
    private static final Long BOOK_ID = 2117533782561947649L;
    private static final Long DEFAULT_ACCOUNT_ID = 2117533782561947650L;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Transaction.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), AccountBook.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Account.class);

        bookOwnershipGuard = new BookOwnershipGuard(accountBookMapper, null);
        cacheVersionService = new BookCacheVersionService();
        objectMapper = JsonMapper.builder()
                .addModule(new JacksonConfig().longToStringModule())
                .build();
        service = new TransactionImportExportService(
                transactionMapper,
                accountMapper,
                userCategoryService,
                bookOwnershipGuard,
                cacheVersionService,
                objectMapper);

        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(USER_ID, null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void stubOwnedBookAndCategories() {
        AccountBook book = new AccountBook();
        book.setId(BOOK_ID);
        book.setOwnerId(USER_ID);
        when(accountBookMapper.selectList(any())).thenReturn(List.of(book));

        when(userCategoryService.listAll())
                .thenReturn(List.of(
                        new CategoryResponse(11L, "餐饮", 0, "🍔", "#ff6b35", 0L, 1, 1, 1),
                        new CategoryResponse(19L, "其他", 0, "💸", "#636e72", 0L, 1, 2, 1),
                        new CategoryResponse(21L, "工资", 1, "💰", "#00b894", 0L, 1, 1, 1)));
    }

    private void stubDefaultAccount() {
        Account acc = new Account();
        acc.setId(DEFAULT_ACCOUNT_ID);
        acc.setBookId(BOOK_ID);
        when(accountMapper.selectOne(any())).thenReturn(acc);
    }

    @Test
    @DisplayName("CSV 模板下载并直接回导入（含 UTF-8 BOM、空 account_id 回退默认账户、空行忽略）")
    void csvTemplateRoundTripImport() {
        stubOwnedBookAndCategories();
        stubDefaultAccount();

        MockHttpServletResponse res = new MockHttpServletResponse();
        service.downloadTemplate("csv", res);
        byte[] templateBytes = res.getContentAsByteArray();
        assertTrue(templateBytes.length > 3);
        assertEquals((byte) 0xEF, templateBytes[0]);
        assertEquals((byte) 0xBB, templateBytes[1]);
        assertEquals((byte) 0xBF, templateBytes[2]);

        // 追加一行缺省 account_id 与一个空行
        String csvWithBlankAccount = new String(templateBytes, StandardCharsets.UTF_8)
                + "\n\"收入\",\"100.55\",\"工资\",\"\",\"\",\"奖金\",\"2026-12-28 09:00:00\"\n\n";
        MockMultipartFile file = new MockMultipartFile(
                "file", "template.csv", "text/csv", csvWithBlankAccount.getBytes(StandardCharsets.UTF_8));

        List<Transaction> saved = new ArrayList<>();
        Map<String, Object> result = service.importTransactions(BOOK_ID, file, "csv", saved::addAll);

        assertEquals(2, result.get("imported"));
        assertEquals(0, ((List<?>) result.get("errors")).size());
        assertEquals(2, saved.size());
        assertEquals(2550, saved.get(0).getAmount());
        assertEquals(11L, saved.get(0).getCategoryId());
        assertEquals(1L, saved.get(0).getAccountId());
        assertNull(saved.get(0).getToAccountId());

        assertEquals(1, saved.get(1).getType());
        assertEquals(10055, saved.get(1).getAmount());
        assertEquals(DEFAULT_ACCOUNT_ID, saved.get(1).getAccountId());
    }

    @Test
    @DisplayName("Excel 模板下载并直接回导入（修复空字符串 to_account_id 崩盘、小数金额截断、日期单元格和雪花 ID）")
    void excelTemplateAndNumericDecimalRoundTrip() throws Exception {
        stubOwnedBookAndCategories();
        stubDefaultAccount();

        // 1. 直接回导入官方 Excel 模板（此前因 to_account_id="" 字符串单元格必抛 IllegalStateException）
        MockHttpServletResponse tplRes = new MockHttpServletResponse();
        service.downloadTemplate("excel", tplRes);
        MockMultipartFile tplFile = new MockMultipartFile(
                "file",
                "import_template.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                tplRes.getContentAsByteArray());

        List<Transaction> tplSaved = new ArrayList<>();
        Map<String, Object> tplResult = service.importTransactions(BOOK_ID, tplFile, "excel", tplSaved::addAll);
        assertEquals(1, tplResult.get("imported"));
        assertEquals(2550, tplSaved.get(0).getAmount());
        assertNull(tplSaved.get(0).getToAccountId());

        // 2. 构造含数值小数金额 (25.50)、Excel 日期单元格、64位雪花 account_id 文本的 Excel
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("tx");
            Row header = sheet.createRow(0);
            String[] cols = {"type", "amount", "category", "account_id", "to_account_id", "remark", "trans_time"};
            for (int i = 0; i < cols.length; i++) {
                header.createCell(i).setCellValue(cols[i]);
            }
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue("支出");
            row.createCell(1).setCellValue(25.50); // NUMERIC 小数
            row.createCell(2).setCellValue("餐饮");
            row.createCell(3).setCellValue("2117533782561947650"); // 64位雪花 ID
            row.createCell(4).setCellValue(""); // 空字符串
            row.createCell(5).setCellValue("咖啡");
            var dateCell = row.createCell(6);
            dateCell.setCellValue(LocalDateTime.of(2026, 12, 28, 14, 30, 0));
            CellStyle dateStyle = wb.createCellStyle();
            CreationHelper helper = wb.getCreationHelper();
            dateStyle.setDataFormat(helper.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
            dateCell.setCellStyle(dateStyle);
            wb.write(baos);
        }

        MockMultipartFile numFile = new MockMultipartFile(
                "file",
                "numeric.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                baos.toByteArray());
        List<Transaction> saved = new ArrayList<>();
        Map<String, Object> res = service.importTransactions(BOOK_ID, numFile, "xlsx", saved::addAll);
        assertEquals(1, res.get("imported"));
        assertEquals(2550, saved.get(0).getAmount());
        assertEquals(2117533782561947650L, saved.get(0).getAccountId());
        assertNull(saved.get(0).getToAccountId());
        assertEquals(LocalDateTime.of(2026, 12, 28, 14, 30, 0), saved.get(0).getTransTime());
    }

    @Test
    @DisplayName("Excel 导出保留 64 位雪花 account_id 精度且不写 0 到空 to_account_id")
    void exportExcelPreservesSnowflakeId() throws Exception {
        stubOwnedBookAndCategories();

        Transaction tx = new Transaction();
        tx.setId(2117533782561947777L);
        tx.setBookId(BOOK_ID);
        tx.setType(0);
        tx.setAmount(12345);
        tx.setAccountId(2117533782561947659L);
        tx.setToAccountId(null);
        tx.setCategoryId(11L);
        tx.setRemark("=SUM(A1)");
        tx.setTransTime(LocalDateTime.of(2026, 12, 28, 12, 30, 0));
        when(transactionMapper.selectList(any())).thenReturn(List.of(tx));

        MockHttpServletResponse res = new MockHttpServletResponse();
        service.exportTransactions(BOOK_ID, "2026-12", null, "excel", res);

        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(res.getContentAsByteArray()))) {
            Row row = wb.getSheetAt(0).getRow(1);
            assertEquals("123.45", row.getCell(1).getStringCellValue());
            assertEquals("2117533782561947659", row.getCell(3).getStringCellValue());
            assertEquals("", row.getCell(4).getStringCellValue());
            assertEquals("'=SUM(A1)", row.getCell(5).getStringCellValue());
            assertEquals("2026-12-28 12:30:00", row.getCell(6).getStringCellValue());
        }
    }

    @Test
    @DisplayName("JSON 模板下载并回导入，非法 JSON 抛出明确 BizException")
    void jsonTemplateRoundTripAndInvalidJson() {
        stubOwnedBookAndCategories();
        stubDefaultAccount();

        MockHttpServletResponse res = new MockHttpServletResponse();
        service.downloadTemplate("json", res);
        MockMultipartFile file =
                new MockMultipartFile("file", "import_template.json", "application/json", res.getContentAsByteArray());

        List<Transaction> saved = new ArrayList<>();
        Map<String, Object> result = service.importTransactions(BOOK_ID, file, "json", saved::addAll);
        assertEquals(1, result.get("imported"));
        assertEquals(2550, saved.get(0).getAmount());

        MockMultipartFile badJson = new MockMultipartFile(
                "file", "bad.json", "application/json", "{not-an-array}".getBytes(StandardCharsets.UTF_8));
        BizException ex =
                assertThrows(BizException.class, () -> service.importTransactions(BOOK_ID, badJson, "json", x -> {}));
        assertTrue(ex.getMessage().contains("JSON"));
    }

    @Test
    @DisplayName("导出与导入参数边界校验抛出清晰 BizException")
    void parameterValidationThrowsBizException() {
        AccountBook book = new AccountBook();
        book.setId(BOOK_ID);
        book.setOwnerId(USER_ID);
        lenient().when(accountBookMapper.selectList(any())).thenReturn(List.of(book));

        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThrows(BizException.class, () -> service.exportTransactions(BOOK_ID, "2026-13", null, "csv", res));
        assertThrows(BizException.class, () -> service.exportTransactions(BOOK_ID, null, "26", "csv", res));
        assertThrows(BizException.class, () -> service.exportTransactions(BOOK_ID, null, null, "csv", res));
        assertThrows(BizException.class, () -> service.exportTransactions(BOOK_ID, "2026-12", null, "pdf", res));

        MockMultipartFile emptyFile = new MockMultipartFile("file", "empty.csv", "text/csv", new byte[0]);
        assertThrows(BizException.class, () -> service.importTransactions(BOOK_ID, emptyFile, "csv", x -> {}));

        MockMultipartFile badExcel = new MockMultipartFile(
                "file", "fake.xlsx", "application/octet-stream", "not-zip".getBytes(StandardCharsets.UTF_8));
        assertThrows(BizException.class, () -> service.importTransactions(BOOK_ID, badExcel, "excel", x -> {}));
    }
}
