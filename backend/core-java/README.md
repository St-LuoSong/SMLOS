# SMLOS Java 主业务后端（`backend/core-java/`）

基于 **JDK 21 + Spring Boot 3.4 + Spring Security + MyBatis-Plus + Flyway** 构建。

## 本地运行

> **Windows 提示**：如果系统全局 `JAVA_HOME` 仍指向 JDK 17，请在当前终端指定 JDK 21：
> ```powershell
> $env:JAVA_HOME = "C:\Program Files\Java\jdk-21.0.12.1"
> ```

```powershell
# 编译与单元测试
mvn test

# 启动服务（默认监听 http://localhost:8080，自动执行 Flyway 迁移）
mvn spring-boot:run
```

## 基线接口

- `GET /api/health`：综合健康检查（检测 MySQL、Valkey/Redis 及下游 `ai-python` / `litellm` 连通性）
- `GET /api/v1/system/meta`：返回可配置品牌名、注册模式、默认主题策略及版本信息
- `GET /actuator/health`：Spring Boot Actuator 探针
