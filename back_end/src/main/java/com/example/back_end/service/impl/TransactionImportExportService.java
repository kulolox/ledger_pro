package com.example.back_end.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.back_end.common.BizException;
import com.example.back_end.dto.request.TransactionRequest;
import com.example.back_end.dto.response.TransactionResponse;
import com.example.back_end.entity.Transaction;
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
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 交易导入/导出/模板下载独立服务（从 TransactionServiceImpl 拆分，单一职责）：
 * - 年度导出改用 1 次全年范围查询（替代 12 次月查询）；
 * - Excel 导出采用 SXSSFWorkbook 流式写入 + try-with-resources，降低大账单内存峰值并杜绝资源泄漏；
 * - 统一使用 Spring Boot 4 托管的 Jackson 3 ObjectMapper。
 */
@Service
@Slf4j
public class TransactionImportExportService {

    private static final String[] CSV_HEADERS = {
        "type", "amount", "category", "account_id", "to_account_id", "remark", "trans_time"
    };

    private static final int MAX_IMPORT_ROWS = 5000;

    private final TransactionMapper transactionMapper;
    private final IUserCategoryService userCategoryService;
    private final BookOwnershipGuard bookOwnershipGuard;
    private final BookCacheVersionService cacheVersionService;
    private final ObjectMapper objectMapper;

    public TransactionImportExportService(
            TransactionMapper transactionMapper,
            IUserCategoryService userCategoryService,
            BookOwnershipGuard bookOwnershipGuard,
            BookCacheVersionService cacheVersionService,
            ObjectMapper objectMapper) {
        this.transactionMapper = transactionMapper;
        this.userCategoryService = userCategoryService;
        this.bookOwnershipGuard = bookOwnershipGuard;
        this.cacheVersionService = cacheVersionService;
        this.objectMapper = objectMapper;
    }

    public void exportTransactions(
            Long bookId, String month, String year, String format, HttpServletResponse response) {
        bookOwnershipGuard.requireOwned(bookId);
        Map<Long, String> categoryMap = categoryNameMap();

        LocalDateTime rangeStart;
        LocalDateTime rangeEnd;
        String safePeriod;
        if (year != null && !year.isBlank()) {
            rangeStart = LocalDateTime.parse(year.trim() + "-01-01T00:00:00");
            rangeEnd = rangeStart.plusYears(1);
            safePeriod = year.replaceAll("[\\\\/:*?\"<>|]", "_");
        } else if (month != null && !month.isBlank()) {
            rangeStart = LocalDateTime.parse(month.trim() + "-01T00:00:00");
            rangeEnd = rangeStart.plusMonths(1);
            safePeriod = month.replaceAll("[\\\\/:*?\"<>|]", "_");
        } else {
            throw new BizException("请提供 month 或 year 参数");
        }

        // 单次范围查询（覆盖整月或整年），彻底消除年度导出 12 次循环查询
        List<TransactionResponse> txs = queryRange(bookId, rangeStart, rangeEnd);

        String fileExt = "excel".equals(format) ? "xlsx" : format;
        String filename = "transactions_" + safePeriod + "." + fileExt;
        response.setCharacterEncoding("UTF-8");

        try {
            switch (format) {
                case "csv" -> exportCsv(txs, categoryMap, response, filename);
                case "excel" -> exportExcel(txs, categoryMap, response, filename);
                case "json" -> exportJson(txs, categoryMap, response, filename);
                default -> throw new BizException("不支持的导出格式: " + format);
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("导出失败", e);
        } finally {
            log.info(
                    "导出交易 userId={} bookId={} format={} period={} count={}",
                    AuthUtils.getCurrentUserId(),
                    bookId,
                    format,
                    safePeriod,
                    txs.size());
        }
    }

    public Map<String, Object> importTransactions(
            Long bookId, MultipartFile file, String format, Consumer<List<Transaction>> batchSaver) {
        bookOwnershipGuard.requireOwned(bookId);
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

            List<String> errors = new ArrayList<>();
            List<TransactionRequest> items =
                    switch (format) {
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
                    Transaction tx = toEntity(req);
                    tx.setBookId(bookId);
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
                    format,
                    items.size(),
                    txs.size(),
                    errors.size());
            return Map.of("imported", txs.size(), "errors", errors, "total", items.size());
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("导入失败", e);
        }
    }

    public void downloadTemplate(String format, HttpServletResponse response) {
        String fileExt = "excel".equals(format) ? "xlsx" : format;
        String filename = "import_template." + fileExt;
        response.setCharacterEncoding("UTF-8");

        try {
            switch (format) {
                case "csv" -> {
                    setAttachmentHeader(response, "text/csv;charset=UTF-8", filename);
                    try (CSVWriter writer =
                            new CSVWriter(new OutputStreamWriter(response.getOutputStream(), StandardCharsets.UTF_8))) {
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
                        exampleRow.createCell(3).setCellValue(1);
                        exampleRow.createCell(4).setCellValue("");
                        exampleRow.createCell(5).setCellValue("午餐");
                        exampleRow.createCell(6).setCellValue("2025-01-15 12:30:00");
                        workbook.write(response.getOutputStream());
                    }
                }
                case "json" -> {
                    setAttachmentHeader(response, "application/json;charset=UTF-8", filename);
                    List<Map<String, Object>> example = List.of(Map.of(
                            "type", "支出",
                            "amount", "25.50",
                            "category", "餐饮",
                            "account_id", 1,
                            "to_account_id", "",
                            "remark", "午餐",
                            "trans_time", "2025-01-15 12:30:00"));
                    objectMapper.writerWithDefaultPrettyPrinter().writeValue(response.getOutputStream(), example);
                }
                default -> throw new BizException("不支持的模板格式: " + format);
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("模板下载失败", e);
        }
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
        try (CSVWriter writer =
                new CSVWriter(new OutputStreamWriter(response.getOutputStream(), StandardCharsets.UTF_8))) {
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
                row.createCell(3).setCellValue(tx.account_id() != null ? tx.account_id() : 0);
                row.createCell(4).setCellValue(tx.to_account_id() != null ? tx.to_account_id() : 0);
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
            if (headers == null) {
                throw new BizException("CSV 文件为空");
            }
            int idxType = findIndex(headers, "type");
            int idxAmount = findIndex(headers, "amount");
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
        try (Workbook workbook = new XSSFWorkbook(file.getInputStream())) {
            Sheet sheet = workbook.getSheetAt(0);
            Row headerRow = sheet.getRow(0);
            if (headerRow == null) {
                throw new BizException("Excel 文件为空");
            }
            int idxType = findExcelIndex(headerRow, "type");
            int idxAmount = findExcelIndex(headerRow, "amount");
            int idxCategory = findExcelIndex(headerRow, "category");
            if (idxCategory < 0) idxCategory = findExcelIndex(headerRow, "category_id");
            int idxAccountId = findExcelIndex(headerRow, "account_id");
            int idxToAccountId = findExcelIndex(headerRow, "to_account_id");
            int idxRemark = findExcelIndex(headerRow, "remark");
            int idxTransTime = findExcelIndex(headerRow, "trans_time");

            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) continue;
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
        List<Map<String, Object>> rawList = objectMapper.readValue(file.getInputStream(), new TypeReference<>() {});
        List<TransactionRequest> items = new ArrayList<>(rawList.size());
        int itemNum = 0;
        for (Map<String, Object> map : rawList) {
            itemNum++;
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
                        ? TransTimeParser.parse(req.trans_time())
                        : LocalDateTime.now());
        return tx;
    }

    private String formatType(Integer type) {
        return type != null && type == 1 ? "收入" : "支出";
    }

    private String formatAmount(Integer cents) {
        return cents == null ? "0.00" : String.format("%.2f", cents / 100.0);
    }

    private String formatTransTime(String iso) {
        if (iso == null || iso.length() < 19) return iso != null ? iso : "";
        return iso.substring(0, 10) + " " + iso.substring(11, 19);
    }

    private Integer parseType(String s) {
        if (s == null || s.isBlank()) return 0;
        String trimmed = s.trim();
        if ("收入".equals(trimmed) || "income".equalsIgnoreCase(trimmed)) return 1;
        if ("支出".equals(trimmed) || "expense".equalsIgnoreCase(trimmed)) return 0;
        try {
            return Integer.parseInt(trimmed);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private Integer parseAmount(String s) {
        if (s == null || s.isBlank()) {
            throw new BizException("金额不能为空");
        }
        try {
            double yuan = Double.parseDouble(s.trim());
            if (yuan <= 0) {
                throw new BizException("金额必须大于0");
            }
            double cents = yuan * 100.0;
            if (cents > 2000000000L) {
                throw new BizException("交易金额超出上限(单笔最大 2000 万元)");
            }
            return (int) Math.round(cents);
        } catch (NumberFormatException e) {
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
            if (headers[i].trim().equalsIgnoreCase(name)) return i;
        }
        return -1;
    }

    private int findExcelIndex(Row headerRow, String name) {
        for (int i = 0; i < headerRow.getLastCellNum(); i++) {
            if (getCellString(headerRow, i).trim().equalsIgnoreCase(name)) return i;
        }
        return -1;
    }

    private Long parseLong(String[] row, int idx) {
        if (idx < 0 || idx >= row.length) return null;
        String val = row[idx].trim();
        return val.isEmpty() ? null : Long.parseLong(val);
    }

    private String parseString(String[] row, int idx) {
        if (idx < 0 || idx >= row.length) return null;
        return row[idx].trim();
    }

    private Long getCellLong(Row row, int idx) {
        if (idx < 0 || row.getCell(idx) == null) return null;
        return (long) row.getCell(idx).getNumericCellValue();
    }

    private String getCellString(Row row, int idx) {
        if (idx < 0 || row.getCell(idx) == null) return "";
        var cell = row.getCell(idx);
        return switch (cell.getCellType()) {
            case STRING -> cell.getStringCellValue();
            case NUMERIC -> String.valueOf((long) cell.getNumericCellValue());
            default -> cell.toString();
        };
    }

    private Long toLong(Object val) {
        if (val == null) return null;
        if (val instanceof Number n) return n.longValue();
        String s = val.toString();
        return s.isBlank() ? null : Long.parseLong(s);
    }
}
