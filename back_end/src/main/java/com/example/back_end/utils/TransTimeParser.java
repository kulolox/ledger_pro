package com.example.back_end.utils;

import java.time.LocalDateTime;
import java.time.YearMonth;

/**
 * 交易时间解析工具：兼容 ISO-8601、斜杠分隔、非补零月日（如 2026-11-1 12:30:00）与纯日期。
 */
public final class TransTimeParser {

    private TransTimeParser() {}

    public static LocalDateTime parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return LocalDateTime.now();
        }
        String s = raw.trim().replace('/', '-').replace('T', ' ');
        int dotIdx = s.indexOf('.');
        if (dotIdx > 0) {
            s = s.substring(0, dotIdx);
        }
        if (s.endsWith("Z") || s.endsWith("z")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        int plusIdx = s.indexOf('+');
        if (plusIdx > 0) {
            s = s.substring(0, plusIdx).trim();
        }

        String[] parts = s.split("\\s+");
        String datePart = parts[0];
        String timePart = parts.length > 1 ? parts[1] : "00:00:00";

        String[] d = datePart.split("-");
        if (d.length != 3) {
            throw new IllegalArgumentException("无效的日期格式: " + raw);
        }
        int year = Integer.parseInt(d[0]);
        int month = Integer.parseInt(d[1]);
        int day = Integer.parseInt(d[2]);

        String[] t = timePart.split(":");
        int hour = t.length > 0 && !t[0].isEmpty() ? Integer.parseInt(t[0]) : 0;
        int minute = t.length > 1 && !t[1].isEmpty() ? Integer.parseInt(t[1]) : 0;
        int second = t.length > 2 && !t[2].isEmpty() ? Integer.parseInt(t[2]) : 0;

        return LocalDateTime.of(year, month, day, hour, minute, second);
    }

    public static String extractMonth(String transTime) {
        if (transTime != null && !transTime.isBlank()) {
            try {
                LocalDateTime dt = parse(transTime);
                return String.format("%04d-%02d", dt.getYear(), dt.getMonthValue());
            } catch (Exception ignored) {
                if (transTime.length() >= 7) {
                    return transTime.substring(0, 7);
                }
            }
        }
        return YearMonth.now().toString();
    }
}
