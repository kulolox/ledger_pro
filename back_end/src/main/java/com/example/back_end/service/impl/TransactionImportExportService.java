package com.example.back_end.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.back_end.common.BizException;
import com.example.back_end.dto.request.TransactionRequest;
import com.example.back_end.dto.response.TransactionResponse;
import com.example.back_end.entity.Account;
import com.example.back_end.entity.Transaction;
import com.example.back_end.mapper.AccountMapper;
import com.example.back_end.mapper.TransactionMapper;
import com.example.back_end.service.BookCacheVersionService;
import com.example.back_end.service.BookOwnershipGuard;
import com.example.back_end.service.IUserCategoryService;
import com.example.back_end.utils.AuthUtils;
import com.example.back_end.utils.SanitizeUtils;
import com.example.back_end.utils.TransTimeParser;
import com.opencsv.CSVReader;
import com.opencsv.CSVWriter;
import jakarta.servlet.http.HttpServletResponse;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 交易导入/导出/模板下载独立服务（从 TransactionServiceImpl 拆分，单一职责）：
 * - 年度导出改用 1 次全年范围查询（替代 12 次月查询）；
 * - Excel 导出采用 SXSSFWorkbook 流式写入 + 文本格式 ID（防 64 位雪花精度丢失）；
 * - 统一处理 UTF-8 BOM、Excel 文本/数值/日期单元格、缺省账户回退与清晰业务异常。
 */
@Service
@Slf4j
public class TransactionImportExportService {

    private static final String[] CSV_HEADERS = {
        "type", "amount", "category", "account_id", "to_account_id", "remark", "trans_time"
    };

    private static final int MAX_IMPORT_ROWS = 5000;
    private static final byte[] UTF8_BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
    private static final DateTimeFormatter EXPORT_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final TransactionMapper transactionMapper;
    private final AccountMapper accountMapper;
    private final IUserCategoryService userCategoryService;
    private final BookOwnershipGuard bookOwnershipGuard;
    private final BookCacheVersionService cacheVersionService;
    private final ObjectMapper objectMapper;

    @Autowired
    public TransactionImportExportService(
            TransactionMapper transactionMapper,
            @Autowired(required = false) AccountMapper accountMapper,
            IUserCategoryService userCategoryService,
            BookOwnershipGuard bookOwnershipGuard,
            BookCacheVersionService cacheVersionService,
            ObjectMapper objectMapper) {
        this.transactionMapper = transactionMapper;
        this.accountMapper = accountMapper;
        this.userCategoryService = userCategoryService;
        this.bookOwnershipGuard = bookOwnershipGuard;
        this.cacheVersionService = cacheVersionService;
        this.objectMapper = objectMapper;
    }

    public void exportTransactions(
            Long bookId, String month, String year, String format, HttpServletResponse response) {
        String normalizedFormat = normalizeFormat(format, "不支持的导出格式: " + format);
        bookOwnershipGuard.requireOwned(bookId);

        LocalDateTime rangeStart;
        LocalDateTime rangeEnd;
        String safePeriod;
        if (year != null && !year.isBlank()) {
            String trimmedYear = year.trim();
            if (!trimmedYear.matches("^\\d{4}$")) {
                throw new BizException("年份格式不正确，应为 YYYY");
            }
            rangeStart = LocalDateTime.parse(trimmedYear + "-01-01T00:00:00");
            rangeEnd = rangeStart.plusYears(1);
            safePeriod = trimmedYear;
        } else if (month != null && !month.isBlank()) {
            String trimmedMonth = month.trim();
            if (!trimmedMonth.matches("^\\d{4}-(0[1-9]|1[0-2])$")) {
                throw new BizException("月份格式不正确，应为 YYYY-MM");
            }
            rangeStart = LocalDateTime.parse(trimmedMonth + "-01T00:00:00");
            rangeEnd = rangeStart.plusMonths(1);
            safePeriod = trimmedMonth;
        } else {
            throw new BizException("请提供 month 或 year 参数");
        }

        Map<Long, String> categoryMap = categoryNameMap();
        // 单次范围查询（覆盖整月或整年），彻底消除年度导出 12 次循环查询
        List<TransactionResponse> txs = queryRange(bookId, rangeStart, rangeEnd);

        String fileExt = "excel".equals(normalizedFormat) ? "xlsx" : normalizedFormat;
        String filename = "transactions_" + safePeriod + "." + fileExt;
        response.setCharacterEncoding("UTF-8");

        try {
            switch (normalizedFormat) {
                case "csv" -> exportCsv(txs, categoryMap, response, filename);
                case "excel" -> exportExcel(txs, categoryMap, response, filename);
                case "json" -> exportJson(txs, categoryMap, response, filename);
                default -> throw new BizException("不支持的导出格式: " + format);
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("导出交易失败 bookId={} format={} period={}", bookId, normalizedFormat, safePeriod, e);
            throw new RuntimeException("导出失败", e);
        } finally {
            log.info(
                    "导出交易 userId={} bookId={} format={} period={} count={}",
                    AuthUtils.getCurrentUserId(),
                    bookId,
                    normalizedFormat,
                    safePeriod,
                    txs.size());
        }
    }

    public Map<String, Object> importTransactions(
            Long bookId, MultipartFile file, String format, Consumer<List<Transaction>> batchSaver) {
        String normalizedFormat = normalizeFormat(format, "不支持的导入格式: " + format);
        bookOwnershipGuard.requireOwned(bookId);
        if (file == null || file.isEmpty()) {
            throw new BizException("上传文件不能为空");
        }

        try {
            var allCategories = userCategoryService.listAll();
            Map<String, Long> nameToId = new HashMap<>();
            for (var c : allCategories) {
                nameToId.putIfAbsent(c.type() + ":" + c.name(), c.id());
                nameToId.putIfAbsent(c.name(), c.id());
            }
            Map<Integer, Long> otherCategoryByType = allCategories.stream()
                    .filter(c -> "其他".equals(c.name()))
                    .collect(Collectors.toMap(c -> c.type(), c -> c.id(), (a, b) -> a));
            // 兜底：若用户删除或改名了“其他”分类，回退至同类型首个可用分类
            for (var c : allCategories) {
                otherCategoryByType.putIfAbsent(c.type(), c.id());
            }

            Long defaultAccountId = resolveDefaultAccountId(bookId);

            List<String> errors = new ArrayList<>();
            List<TransactionRequest> items =
                    switch (normalizedFormat) {
                        case "csv" -> parseCsv(file, nameToId, otherCategoryByType, errors);
                        case "excel" -> parseExcel(file, nameToId, otherCategoryByType, errors);
                        case "json" -> parseJson(file, nameToId, otherCategoryByType, errors);
                        default -> throw new BizException("不支持的导入格式: " + format);
                    };

            if (items.isEmpty() && errors.isEmpty()) {
                throw new BizException("文件中没有有效数据");
            }
            if (items.size() > MAX_IMPORT_ROWS) {
                throw new BizException("单次导入流水记录不能超过 5000 条");
            }

            List<Transaction> txs = new ArrayList<>(items.size());
            for (int i = 0; i < items.size(); i++) {
                TransactionRequest req = items.get(i);
                try {
                    Transaction tx = toEntity(req, bookId, defaultAccountId);
                    txs.add(tx);
                } catch (Exception e) {
                    errors.add("第" + (i + 2) + "行: " + e.getMessage());
                }
            }

            if (txs.isEmpty() && !errors.isEmpty()) {
                throw new BizException("所有数据解析失败: " + String.join("; ", errors));
            }

            batchSaver.accept(txs);
            cacheVersionService.bump(AuthUtils.getCurrentUserId(), bookId);

            log.info(
                    "导入交易 userId={} bookId={} format={} total={} imported={} errors={}",
                    AuthUtils.getCurrentUserId(),
                    bookId,
                    normalizedFormat,
                    items.size(),
                    txs.size(),
                    errors.size());
            return Map.of("imported", txs.size(), "errors", errors, "total", items.size());
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("导入交易失败 bookId={} format={}", bookId, normalizedFormat, e);
            throw new RuntimeException("导入失败", e);
        }
    }

    public void downloadTemplate(String format, HttpServletResponse response) {
        String normalizedFormat = normalizeFormat(format, "不支持的模板格式: " + format);
        String fileExt = "excel".equals(normalizedFormat) ? "xlsx" : normalizedFormat;
        String filename = "import_template." + fileExt;
        response.setCharacterEncoding("UTF-8");

        try {
            switch (normalizedFormat) {
                case "csv" -> {
                    setAttachmentHeader(response, "text/csv;charset=UTF-8", filename);
                    OutputStream os = response.getOutputStream();
                    os.write(UTF8_BOM);
                    try (CSVWriter writer = new CSVWriter(new OutputStreamWriter(os, StandardCharsets.UTF_8))) {
                        writer.writeNext(CSV_HEADERS);
                        writer.writeNext(new String[] {"支出", "25.50", "餐饮", "1", "", "午餐", "2025-01-15 12:30:00"});
                        writer.flush();
                    }
                }
                case "excel" -> {
                    setAttachmentHeader(
                            response, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", filename);
                    try (Workbook workbook = new XSSFWorkbook()) {
                        Sheet sheet = workbook.createSheet("import_template");
                        Row headerRow = sheet.createRow(0);
                        for (int i = 0; i < CSV_HEADERS.length; i++) {
                            headerRow.createCell(i).setCellValue(CSV_HEADERS[i]);
                        }
                        Row exampleRow = sheet.createRow(1);
                        exampleRow.createCell(0).setCellValue("支出");
                        exampleRow.createCell(1).setCellValue("25.50");
                        exampleRow.createCell(2).setCellValue("餐饮");
                        exampleRow.createCell(3).setCellValue("1");
                        exampleRow.createCell(4).setCellValue("");
                        exampleRow.createCell(5).setCellValue("午餐");
                        exampleRow.createCell(6).setCellValue("2025-01-15 12:30:00");
                        workbook.write(response.getOutputStream());
                    }
                }
                case "json" -> {
                    setAttachmentHeader(response, "application/json;charset=UTF-8", filename);
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("type", "支出");
                    item.put("amount", "25.50");
                    item.put("category", "餐饮");
                    item.put("account_id", "1");
                    item.put("to_account_id", "");
                    item.put("remark", "午餐");
                    item.put("trans_time", "2025-01-15 12:30:00");
                    objectMapper.writerWithDefaultPrettyPrinter().writeValue(response.getOutputStream(), List.of(item));
                }
                default -> throw new BizException("不支持的模板格式: " + format);
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("模板下载失败 format={}", normalizedFormat, e);
            throw new RuntimeException("模板下载失败", e);
        }
    }

    private String normalizeFormat(String format, String invalidMsg) {
        if (format == null || format.isBlank()) {
            throw new BizException(invalidMsg);
        }
        String normalized = format.trim().toLowerCase(Locale.ROOT);
        if ("xlsx".equals(normalized)) {
            return "excel";
        }
        if (!"csv".equals(normalized) && !"excel".equals(normalized) && !"json".equals(normalized)) {
            throw new BizException(invalidMsg);
        }
        return normalized;
    }

    private Long resolveDefaultAccountId(Long bookId) {
        if (accountMapper == null) {
            return 0L;
        }
        Account first = accountMapper.selectOne(new LambdaQueryWrapper<Account>()
                .select(Account::getId)
                .eq(Account::getBookId, bookId)
                .orderByAsc(Account::getSortOrder)
                .last("LIMIT 1"));
        return first != null && first.getId() != null ? first.getId() : 0L;
    }

    private List<TransactionResponse> queryRange(Long bookId, LocalDateTime start, LocalDateTime end) {
        LambdaQueryWrapper<Transaction> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Transaction::getBookId, bookId)
                .ge(Transaction::getTransTime, start)
                .lt(Transaction::getTransTime, end)
                .orderByDesc(Transaction::getTransTime);
        return transactionMapper.selectList(wrapper).stream()
                .map(TransactionResponse::from)
                .toList();
    }

    private Map<Long, String> categoryNameMap() {
        return userCategoryService.listAll().stream()
                .collect(Collectors.toMap(c -> c.id(), c -> c.name(), (a, b) -> a));
    }

    private void exportCsv(
            List<TransactionResponse> txs, Map<Long, String> categoryMap, HttpServletResponse response, String filename)
            throws Exception {
        setAttachmentHeader(response, "text/csv;charset=UTF-8", filename);
        OutputStream os = response.getOutputStream();
        os.write(UTF8_BOM);
        try (CSVWriter writer = new CSVWriter(new OutputStreamWriter(os, StandardCharsets.UTF_8))) {
            writer.writeNext(CSV_HEADERS);
            for (TransactionResponse tx : txs) {
                writer.writeNext(new String[] {
                    formatType(tx.type()),
                    formatAmount(tx.amount()),
                    tx.category_id() != null ? categoryMap.getOrDefault(tx.category_id(), "") : "",
                    tx.account_id() != null ? String.valueOf(tx.account_id()) : "",
                    tx.to_account_id() != null ? String.valueOf(tx.to_account_id()) : "",
                    SanitizeUtils.sanitizeCsvCell(tx.remark() != null ? tx.remark() : ""),
                    formatTransTime(tx.trans_time())
                });
            }
            writer.flush();
        }
    }

    private void exportExcel(
            List<TransactionResponse> txs, Map<Long, String> categoryMap, HttpServletResponse response, String filename)
            throws Exception {
        setAttachmentHeader(response, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", filename);
        try (SXSSFWorkbook workbook = new SXSSFWorkbook(100)) {
            Sheet sheet = workbook.createSheet("transactions");
            Row headerRow = sheet.createRow(0);
            for (int i = 0; i < CSV_HEADERS.length; i++) {
                headerRow.createCell(i).setCellValue(CSV_HEADERS[i]);
            }
            for (int i = 0; i < txs.size(); i++) {
                TransactionResponse tx = txs.get(i);
                Row row = sheet.createRow(i + 1);
                row.createCell(0).setCellValue(formatType(tx.type()));
                row.createCell(1).setCellValue(formatAmount(tx.amount()));
                row.createCell(2)
                        .setCellValue(tx.category_id() != null ? categoryMap.getOrDefault(tx.category_id(), "") : "");
                // 64 位雪花 ID 必须按文本写入，避免 Excel IEEE-754 double 超过 15 位精度截断
                row.createCell(3).setCellValue(tx.account_id() != null ? String.valueOf(tx.account_id()) : "");
                row.createCell(4).setCellValue(tx.to_account_id() != null ? String.valueOf(tx.to_account_id()) : "");
                row.createCell(5).setCellValue(SanitizeUtils.sanitizeCsvCell(tx.remark() != null ? tx.remark() : ""));
                row.createCell(6).setCellValue(formatTransTime(tx.trans_time()));
            }
            workbook.write(response.getOutputStream());
            workbook.dispose();
        }
    }

    private void exportJson(
            List<TransactionResponse> txs, Map<Long, String> categoryMap, HttpServletResponse response, String filename)
            throws Exception {
        setAttachmentHeader(response, "application/json;charset=UTF-8", filename);
        List<Map<String, Object>> data = txs.stream()
                .map(tx -> {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("type", formatType(tx.type()));
                    map.put("amount", formatAmount(tx.amount()));
                    map.put("category", tx.category_id() != null ? categoryMap.getOrDefault(tx.category_id(), "") : "");
                    if (tx.account_id() != null) map.put("account_id", tx.account_id());
                    if (tx.to_account_id() != null) map.put("to_account_id", tx.to_account_id());
                    map.put("remark", SanitizeUtils.sanitizeCsvCell(tx.remark() != null ? tx.remark() : ""));
                    map.put("trans_time", formatTransTime(tx.trans_time()));
                    return map;
                })
                .toList();
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(response.getOutputStream(), data);
    }

    private void setAttachmentHeader(HttpServletResponse response, String contentType, String filename) {
        response.setContentType(contentType);
        response.setHeader(
                "Content-Disposition",
                "attachment; filename*=UTF-8''" + URLEncoder.encode(filename, StandardCharsets.UTF_8));
    }

    private List<TransactionRequest> parseCsv(
            MultipartFile file, Map<String, Long> nameToId, Map<Integer, Long> otherCategoryByType, List<String> errors)
            throws Exception {
        List<TransactionRequest> items = new ArrayList<>();
        try (Reader reader = new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8);
                CSVReader csvReader = new CSVReader(reader)) {
            String[] headers = csvReader.readNext();
            if (headers == null || headers.length == 0) {
                throw new BizException("CSV 文件为空");
            }
            // 去除 Excel/记事本 UTF-8 BOM 头，防止首列 "type" 无法匹配
            if (headers[0] != null && headers[0].startsWith("\uFEFF")) {
                headers[0] = headers[0].substring(1);
            }
            int idxType = findIndex(headers, "type");
            int idxAmount = findIndex(headers, "amount");
            if (idxAmount < 0) {
                throw new BizException("CSV 缺少必需列: amount");
            }
            int idxCategory = findIndex(headers, "category");
            if (idxCategory < 0) idxCategory = findIndex(headers, "category_id");
            int idxAccountId = findIndex(headers, "account_id");
            int idxToAccountId = findIndex(headers, "to_account_id");
            int idxRemark = findIndex(headers, "remark");
            int idxTransTime = findIndex(headers, "trans_time");

            String[] row;
            int lineNum = 1;
            while ((row = csvReader.readNext()) != null) {
                lineNum++;
                if (isBlankCsvRow(row)) {
                    continue;
                }
                try {
                    int type = parseType(parseString(row, idxType));
                    items.add(new TransactionRequest(
                            null,
                            type,
                            parseAmount(parseString(row, idxAmount)),
                            parseLong(row, idxAccountId),
                            parseLong(row, idxToAccountId),
                            parseCategory(parseString(row, idxCategory), type, nameToId, otherCategoryByType),
                            parseString(row, idxRemark),
                            parseString(row, idxTransTime)));
                } catch (Exception e) {
                    errors.add("第" + lineNum + "行: " + e.getMessage());
                }
            }
        }
        return items;
    }

    private List<TransactionRequest> parseExcel(
            MultipartFile file, Map<String, Long> nameToId, Map<Integer, Long> otherCategoryByType, List<String> errors)
            throws Exception {
        List<TransactionRequest> items = new ArrayList<>();
        Workbook workbook;
        try {
            workbook = new XSSFWorkbook(file.getInputStream());
        } catch (Exception e) {
            throw new BizException("Excel 文件解析失败，请确认上传有效的 .xlsx 文件");
        }
        try (workbook) {
            if (workbook.getNumberOfSheets() == 0) {
                throw new BizException("Excel 文件为空");
            }
            Sheet sheet = workbook.getSheetAt(0);
            Row headerRow = sheet.getRow(0);
            if (headerRow == null) {
                throw new BizException("Excel 文件为空");
            }
            int idxType = findExcelIndex(headerRow, "type");
            int idxAmount = findExcelIndex(headerRow, "amount");
            if (idxAmount < 0) {
                throw new BizException("Excel 缺少必需列: amount");
            }
            int idxCategory = findExcelIndex(headerRow, "category");
            if (idxCategory < 0) idxCategory = findExcelIndex(headerRow, "category_id");
            int idxAccountId = findExcelIndex(headerRow, "account_id");
            int idxToAccountId = findExcelIndex(headerRow, "to_account_id");
            int idxRemark = findExcelIndex(headerRow, "remark");
            int idxTransTime = findExcelIndex(headerRow, "trans_time");

            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (isBlankExcelRow(row)) continue;
                try {
                    int type = parseType(getCellString(row, idxType));
                    items.add(new TransactionRequest(
                            null,
                            type,
                            parseAmount(getCellString(row, idxAmount)),
                            getCellLong(row, idxAccountId),
                            getCellLong(row, idxToAccountId),
                            parseCategory(getCellString(row, idxCategory), type, nameToId, otherCategoryByType),
                            getCellString(row, idxRemark),
                            getCellString(row, idxTransTime)));
                } catch (Exception e) {
                    errors.add("第" + (i + 1) + "行: " + e.getMessage());
                }
            }
        }
        return items;
    }

    private List<TransactionRequest> parseJson(
            MultipartFile file, Map<String, Long> nameToId, Map<Integer, Long> otherCategoryByType, List<String> errors)
            throws Exception {
        List<Map<String, Object>> rawList;
        try {
            rawList = objectMapper.readValue(file.getInputStream(), new TypeReference<>() {});
        } catch (JacksonException e) {
            throw new BizException("JSON 文件格式不正确，应为交易记录数组");
        }
        if (rawList == null) {
            return List.of();
        }
        List<TransactionRequest> items = new ArrayList<>(rawList.size());
        int itemNum = 0;
        for (Map<String, Object> map : rawList) {
            itemNum++;
            if (map == null || map.isEmpty()) {
                continue;
            }
            try {
                Object typeVal = map.get("type");
                Object amountVal = map.get("amount");
                Object categoryVal = map.getOrDefault("category", map.get("category_id"));
                int type = parseType(typeVal != null ? typeVal.toString() : "");
                items.add(new TransactionRequest(
                        null,
                        type,
                        parseAmount(amountVal != null ? amountVal.toString() : ""),
                        toLong(map.get("account_id")),
                        toLong(map.get("to_account_id")),
                        parseCategory(
                                categoryVal != null ? categoryVal.toString() : "", type, nameToId, otherCategoryByType),
                        map.get("remark") != null ? map.get("remark").toString() : "",
                        map.get("trans_time") != null ? map.get("trans_time").toString() : ""));
            } catch (Exception e) {
                errors.add("第" + itemNum + "条: " + e.getMessage());
            }
        }
        return items;
    }

    private Transaction toEntity(TransactionRequest req, Long bookId, Long defaultAccountId) {
        if (req.amount() == null || req.amount() <= 0) {
            throw new BizException("交易金额必须大于0");
        }
        if (req.type() == null || (req.type() != 0 && req.type() != 1 && req.type() != 2)) {
            throw new BizException("无效的交易类型");
        }
        if (req.remark() != null && req.remark().length() > 500) {
            throw new BizException("备注长度不能超过500字");
        }
        LocalDateTime transTime;
        if (req.trans_time() != null && !req.trans_time().isBlank()) {
            try {
                transTime = TransTimeParser.parse(req.trans_time());
            } catch (Exception e) {
                throw new BizException("交易时间格式不正确: " + req.trans_time());
            }
        } else {
            transTime = LocalDateTime.now();
        }

        Long accountId = req.account_id() != null && req.account_id() > 0 ? req.account_id() : defaultAccountId;
        Long toAccountId = req.to_account_id() != null && req.to_account_id() > 0 ? req.to_account_id() : null;

        Transaction tx = new Transaction();
        tx.setBookId(bookId);
        tx.setType(req.type());
        tx.setAmount(req.amount());
        tx.setAccountId(accountId);
        tx.setToAccountId(toAccountId);
        tx.setCategoryId(req.category_id());
        tx.setRemark(req.remark() != null ? SanitizeUtils.escapeHtml(req.remark()) : "");
        tx.setTransTime(transTime);
        return tx;
    }

    private String formatType(Integer type) {
        if (type == null) return "支出";
        return switch (type) {
            case 1 -> "收入";
            case 2 -> "转账";
            default -> "支出";
        };
    }

    private String formatAmount(Integer cents) {
        return cents == null ? "0.00" : String.format(Locale.ROOT, "%.2f", cents / 100.0);
    }

    private String formatTransTime(String iso) {
        if (iso == null || iso.isBlank()) return "";
        try {
            return TransTimeParser.parse(iso).format(EXPORT_TIME_FORMATTER);
        } catch (Exception e) {
            return iso.replace('T', ' ');
        }
    }

    private Integer parseType(String s) {
        if (s == null || s.isBlank()) return 0;
        String trimmed = s.trim();
        if ("收入".equals(trimmed) || "income".equalsIgnoreCase(trimmed)) return 1;
        if ("支出".equals(trimmed) || "expense".equalsIgnoreCase(trimmed)) return 0;
        if ("转账".equals(trimmed) || "transfer".equalsIgnoreCase(trimmed)) return 2;
        try {
            int val = Integer.parseInt(trimmed);
            if (val != 0 && val != 1 && val != 2) {
                throw new BizException("无效的交易类型: " + s);
            }
            return val;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private Integer parseAmount(String s) {
        if (s == null || s.isBlank()) {
            throw new BizException("金额不能为空");
        }
        try {
            BigDecimal yuan = new BigDecimal(s.trim());
            if (yuan.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BizException("金额必须大于0");
            }
            long cents = yuan.movePointRight(2)
                    .setScale(0, java.math.RoundingMode.HALF_UP)
                    .longValueExact();
            if (cents <= 0) {
                throw new BizException("金额必须大于0");
            }
            if (cents > 2000000000L) {
                throw new BizException("交易金额超出上限(单笔最大 2000 万元)");
            }
            return (int) cents;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("金额格式不正确: " + s);
        }
    }

    private Long parseCategory(
            String s, Integer type, Map<String, Long> nameToId, Map<Integer, Long> otherCategoryByType) {
        if (s == null || s.isBlank()) return otherCategoryByType.get(type);
        String trimmed = s.trim();
        Long id = nameToId.get(type + ":" + trimmed);
        if (id == null) id = nameToId.get(trimmed);
        if (id != null) return id;
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException e) {
            return otherCategoryByType.get(type);
        }
    }

    private int findIndex(String[] headers, String name) {
        for (int i = 0; i < headers.length; i++) {
            if (headers[i] != null && headers[i].trim().equalsIgnoreCase(name)) return i;
        }
        return -1;
    }

    private int findExcelIndex(Row headerRow, String name) {
        for (int i = 0; i < headerRow.getLastCellNum(); i++) {
            String header = getCellString(headerRow, i).trim();
            if (header.startsWith("\uFEFF")) {
                header = header.substring(1).trim();
            }
            if (header.equalsIgnoreCase(name)) return i;
        }
        return -1;
    }

    private boolean isBlankCsvRow(String[] row) {
        if (row == null || row.length == 0) return true;
        for (String cell : row) {
            if (cell != null && !cell.isBlank()) return false;
        }
        return true;
    }

    private boolean isBlankExcelRow(Row row) {
        if (row == null) return true;
        short last = row.getLastCellNum();
        if (last <= 0) return true;
        for (int i = 0; i < last; i++) {
            if (!getCellString(row, i).isBlank()) {
                return false;
            }
        }
        return true;
    }

    private Long parseLong(String[] row, int idx) {
        if (idx < 0 || idx >= row.length || row[idx] == null) return null;
        return parseLongText(row[idx]);
    }

    private String parseString(String[] row, int idx) {
        if (idx < 0 || idx >= row.length || row[idx] == null) return null;
        return row[idx].trim();
    }

    private Long getCellLong(Row row, int idx) {
        if (idx < 0 || row == null || row.getCell(idx) == null) return null;
        Cell cell = row.getCell(idx);
        CellType effectiveType =
                cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
        return switch (effectiveType) {
            case BLANK -> null;
            case NUMERIC -> (long) cell.getNumericCellValue();
            case STRING -> parseLongText(cell.getStringCellValue());
            default -> parseLongText(cell.toString());
        };
    }

    private String getCellString(Row row, int idx) {
        if (idx < 0 || row == null || row.getCell(idx) == null) return "";
        Cell cell = row.getCell(idx);
        CellType effectiveType =
                cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
        return switch (effectiveType) {
            case BLANK -> "";
            case STRING -> cell.getStringCellValue().trim();
            case NUMERIC -> {
                if (DateUtil.isCellDateFormatted(cell)) {
                    yield cell.getLocalDateTimeCellValue().format(EXPORT_TIME_FORMATTER);
                }
                yield BigDecimal.valueOf(cell.getNumericCellValue())
                        .stripTrailingZeros()
                        .toPlainString();
            }
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            default -> cell.toString().trim();
        };
    }

    private Long toLong(Object val) {
        if (val == null) return null;
        if (val instanceof Number n) return n.longValue();
        return parseLongText(val.toString());
    }

    private Long parseLongText(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            try {
                return new BigDecimal(s).longValueExact();
            } catch (Exception ex) {
                throw new BizException("ID格式不正确: " + raw);
            }
        }
    }
}
