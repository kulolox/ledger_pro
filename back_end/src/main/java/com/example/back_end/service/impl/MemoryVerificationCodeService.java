package com.example.back_end.service.impl;

import com.example.back_end.service.IVerificationCodeService;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

@Slf4j
public class MemoryVerificationCodeService implements IVerificationCodeService {

    private static final int MAX_ENTRIES = 10_000;

    private record ExpiringItem(String value, long expireAt) {
        boolean isExpired(long now) {
            return now > expireAt;
        }
    }

    private final Map<String, ExpiringItem> captchaMap = new ConcurrentHashMap<>();
    private final Map<String, ExpiringItem> regCodeMap = new ConcurrentHashMap<>();
    private final Map<String, Long> cooldownMap = new ConcurrentHashMap<>();

    @Override
    public void saveCaptcha(String captchaKey, String code, long ttlSeconds) {
        if (captchaKey == null || code == null) return;
        if (captchaMap.size() >= MAX_ENTRIES) {
            cleanupExpired();
        }
        captchaMap.put(
                captchaKey, new ExpiringItem(code.toUpperCase(), System.currentTimeMillis() + ttlSeconds * 1000));
    }

    @Override
    public boolean verifyAndInvalidateCaptcha(String captchaKey, String code) {
        if (captchaKey == null || code == null) return false;
        ExpiringItem item = captchaMap.remove(captchaKey);
        if (item == null || item.isExpired(System.currentTimeMillis())) {
            return false;
        }
        return item.value().equalsIgnoreCase(code.trim());
    }

    @Override
    public void saveRegisterCode(String email, String code, long ttlSeconds) {
        if (email == null || code == null) return;
        if (regCodeMap.size() >= MAX_ENTRIES) {
            cleanupExpired();
        }
        regCodeMap.put(
                email.toLowerCase().trim(),
                new ExpiringItem(code.trim(), System.currentTimeMillis() + ttlSeconds * 1000));
    }

    @Override
    public boolean verifyAndInvalidateRegisterCode(String email, String code) {
        if (email == null || code == null) return false;
        String key = email.toLowerCase().trim();
        ExpiringItem item = regCodeMap.get(key);
        if (item != null
                && !item.isExpired(System.currentTimeMillis())
                && item.value().equals(code.trim())) {
            regCodeMap.remove(key);
            return true;
        }
        return false;
    }

    @Override
    public boolean isRegisterCooldown(String email) {
        if (email == null) return false;
        String key = email.toLowerCase().trim();
        Long expireAt = cooldownMap.get(key);
        if (expireAt == null) return false;
        if (System.currentTimeMillis() > expireAt) {
            cooldownMap.remove(key, expireAt);
            return false;
        }
        return true;
    }

    @Override
    public void setRegisterCooldown(String email, long cooldownSeconds) {
        if (email == null) return;
        cooldownMap.put(email.toLowerCase().trim(), System.currentTimeMillis() + cooldownSeconds * 1000);
    }

    @Scheduled(fixedDelay = 300_000)
    public void cleanupExpired() {
        long now = System.currentTimeMillis();
        captchaMap.entrySet().removeIf(e -> e.getValue().isExpired(now));
        regCodeMap.entrySet().removeIf(e -> e.getValue().isExpired(now));
        cooldownMap.entrySet().removeIf(e -> now > e.getValue());
    }
}
