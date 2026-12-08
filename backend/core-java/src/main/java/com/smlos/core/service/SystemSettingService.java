package com.smlos.core.service;

import com.smlos.core.config.SmlosProperties;
import com.smlos.core.entity.SysSetting;
import com.smlos.core.mapper.SysSettingMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
public class SystemSettingService {

    public static final String KEY_BRAND_NAME = "brand_name";
    public static final String KEY_REGISTRATION_MODE = "registration_mode";
    public static final String KEY_LARGE_DOC_THRESHOLD = "large_doc_page_threshold";

    public static final String REG_MODE_OPEN = "OPEN";
    public static final String REG_MODE_INVITE_ONLY = "INVITE_ONLY";

    private final SysSettingMapper sysSettingMapper;
    private final SmlosProperties properties;

    public SystemSettingService(SysSettingMapper sysSettingMapper, SmlosProperties properties) {
        this.sysSettingMapper = sysSettingMapper;
        this.properties = properties;
    }

    public String getBrandName() {
        String fallback = (properties.brand() != null && properties.brand().name() != null)
                ? properties.brand().name()
                : "SMLOS 智学助手";
        return getString(KEY_BRAND_NAME, fallback);
    }

    public String getRegistrationMode() {
        return getString(KEY_REGISTRATION_MODE, REG_MODE_OPEN);
    }

    public int getLargeDocPageThreshold() {
        return getInt(KEY_LARGE_DOC_THRESHOLD, 50);
    }

    public String getString(String key, String fallback) {
        SysSetting setting = sysSettingMapper.selectById(key);
        if (setting != null && setting.getSettingValue() != null && !setting.getSettingValue().isBlank()) {
            return setting.getSettingValue();
        }
        return fallback;
    }

    public int getInt(String key, int fallback) {
        String raw = getString(key, null);
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public void upsert(String key, String value, String description, Long updatedBy) {
        SysSetting existing = sysSettingMapper.selectById(key);
        if (existing == null) {
            SysSetting setting = new SysSetting();
            setting.setSettingKey(key);
            setting.setSettingValue(value);
            setting.setDescription(description);
            setting.setUpdatedBy(updatedBy);
            setting.setUpdatedAt(LocalDateTime.now());
            sysSettingMapper.insert(setting);
        } else {
            existing.setSettingValue(value);
            if (description != null) {
                existing.setDescription(description);
            }
            existing.setUpdatedBy(updatedBy);
            existing.setUpdatedAt(LocalDateTime.now());
            sysSettingMapper.updateById(existing);
        }
    }
}
