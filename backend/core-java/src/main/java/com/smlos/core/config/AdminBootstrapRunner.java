package com.smlos.core.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smlos.core.entity.SysUser;
import com.smlos.core.mapper.SysUserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class AdminBootstrapRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);

    private final SmlosProperties properties;
    private final SysUserMapper sysUserMapper;
    private final PasswordEncoder passwordEncoder;

    public AdminBootstrapRunner(
            SmlosProperties properties,
            SysUserMapper sysUserMapper,
            PasswordEncoder passwordEncoder
    ) {
        this.properties = properties;
        this.sysUserMapper = sysUserMapper;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (properties.auth() == null || properties.auth().bootstrapAdmin() == null) {
            return;
        }
        SmlosProperties.Auth.BootstrapAdmin cfg = properties.auth().bootstrapAdmin();
        if (!cfg.enabled() || cfg.username() == null || cfg.username().isBlank()
                || cfg.password() == null || cfg.password().isBlank()) {
            return;
        }

        Long adminCount = sysUserMapper.selectCount(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getRole, "ADMIN")
        );
        if (adminCount != null && adminCount > 0) {
            return;
        }

        SysUser existing = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, cfg.username())
        );
        if (existing != null) {
            existing.setRole("ADMIN");
            existing.setStatus(1);
            sysUserMapper.updateById(existing);
            log.info("Promoted existing user '{}' to ADMIN role", cfg.username());
            return;
        }

        SysUser admin = new SysUser();
        admin.setUsername(cfg.username().trim());
        admin.setEmail(cfg.email() != null && !cfg.email().isBlank() ? cfg.email().trim() : null);
        admin.setPasswordHash(passwordEncoder.encode(cfg.password()));
        admin.setNickname(cfg.nickname() != null && !cfg.nickname().isBlank() ? cfg.nickname().trim() : "系统管理员");
        admin.setBio("系统默认管理员账号");
        admin.setRole("ADMIN");
        admin.setThemePreference("system");
        admin.setStatus(1);
        sysUserMapper.insert(admin);
        log.info("Bootstrapped default ADMIN account '{}'", admin.getUsername());
    }
}
