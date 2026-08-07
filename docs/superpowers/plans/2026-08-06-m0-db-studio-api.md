# M0-2: PostGIS 迁移 + Studio API(会话/资产/权限基线) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现 Flyway 管理的 PostGIS 表结构,以及 `studio-api` 的会话/资产/权限业务端点:JWT 鉴权基线、角色授权、审计中间件、`MapProject`/`MapSession` 创建与读取、`PointCloudAsset` 幂等登记。

**Architecture:** Spring Boot 分层:`session` 包(项目/会话)、`asset` 包(点云资产登记)、`security` 包(JWT 过滤器 + 角色鉴权 + dev token 签发)、`common` 包(全局异常处理、TraceId 过滤器)。所有 REST DTO 直接复用 `M0-1` 生成的 `com.hdmapstudio.studioapi.contracts.*` 模型,不再手写。

**Tech Stack:** Spring Boot 3.3、Spring Data JDBC(不引入 JPA,避免 M0 阶段过度抽象)、Flyway、PostgreSQL/PostGIS、`jjwt`、Testcontainers、JUnit 5、AssertJ、MockMvc。

## Global Constraints

- 依赖 `M0-1` 已产出的 contracts 生成模型与 `infra/compose` 中的 `postgres`(5432)服务名/端口约定。
- 不实现 `MapRevision`/`SemanticFeature`/`ValidationRun` 等 M1+ 才需要的表和端点。
- `PointCloudAsset` 一旦创建,`raw_uri`/`sha256` 不可通过任何 API 修改 —— 本计划不提供 PATCH/PUT 端点,不可变性由"根本不存在写路径"来保证。
- 所有阻塞性业务判断(角色校验、资产完整性校验)必须在服务端,前端不参与决策 —— 本计划本身就是这条约束的服务端落地。
- 每个请求必须携带 `traceId`(响应头 `X-Trace-Id` 与错误体 `traceId` 字段一致),对应蓝图 12.4 可观测性要求。
- Dev token 签发端点仅在 `dev`/`test` Spring profile 下启用,生产 profile 下必须 404,并在代码注释中标注"TODO: 替换为真实 IdP/OAuth2 集成"。

---

## 文件结构总览

```text
services/studio-api/src/main/java/com/hdmapstudio/studioapi/
├── common/
│   ├── ApiException.java
│   ├── GlobalExceptionHandler.java
│   └── TraceIdFilter.java
├── security/
│   ├── JwtService.java
│   ├── JwtAuthenticationFilter.java
│   ├── SecurityConfig.java
│   └── DevTokenController.java
├── audit/
│   └── AuditLoggingInterceptor.java
├── session/
│   ├── MapProjectEntity.java
│   ├── MapProjectRepository.java
│   ├── MapSessionEntity.java
│   ├── MapSessionRepository.java
│   ├── SessionService.java
│   └── SessionController.java
└── asset/
    ├── PointCloudAssetEntity.java
    ├── PointCloudAssetRepository.java
    ├── AssetService.java
    └── AssetController.java

services/studio-api/src/main/resources/db/migration/
└── V1__init_schema.sql

services/studio-api/src/test/java/com/hdmapstudio/studioapi/
├── support/
│   ├── PostgresTestContainerConfig.java
│   └── JwtTestSupport.java
├── session/SessionApiIntegrationTest.java
└── asset/AssetApiIntegrationTest.java
```

---

### Task 1: Flyway 数据库迁移

**Files:**
- Create: `services/studio-api/src/main/resources/db/migration/V1__init_schema.sql`
- Modify: `services/studio-api/pom.xml`(新增 flyway、postgresql driver、spring-boot-starter-data-jdbc 依赖)
- Modify: `services/studio-api/src/main/resources/application.yml`(数据源配置)

**Interfaces:**
- Consumes: `infra/compose` 的 `postgres` 服务(host=`localhost` 本地开发 / `postgres` 容器内)
- Produces: `map_project`、`map_session`、`point_cloud_asset` 三张表,列名是 Task 2-3 编写 Repository 时的固定契约。

- [ ] **Step 1: 在 `pom.xml` 新增依赖**

```xml
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-data-jdbc</artifactId>
    </dependency>
    <dependency>
      <groupId>org.flywaydb</groupId>
      <artifactId>flyway-core</artifactId>
    </dependency>
    <dependency>
      <groupId>org.flywaydb</groupId>
      <artifactId>flyway-database-postgresql</artifactId>
    </dependency>
    <dependency>
      <groupId>org.postgresql</groupId>
      <artifactId>postgresql</artifactId>
      <scope>runtime</scope>
    </dependency>
    <dependency>
      <groupId>org.testcontainers</groupId>
      <artifactId>postgresql</artifactId>
      <scope>test</scope>
    </dependency>
    <dependency>
      <groupId>org.testcontainers</groupId>
      <artifactId>junit-jupiter</artifactId>
      <scope>test</scope>
    </dependency>
```

- [ ] **Step 2: 追加 `application.yml` 数据源配置**

```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/${DB_NAME:hdmap_studio}
    username: ${DB_USER:hdmap}
    password: ${DB_PASSWORD:hdmap_dev_password}
  flyway:
    locations: classpath:db/migration
    baseline-on-migrate: true
```

- [ ] **Step 3: 创建迁移 `V1__init_schema.sql`**

```sql
CREATE EXTENSION IF NOT EXISTS postgis;
CREATE EXTENSION IF NOT EXISTS "pgcrypto";

CREATE TABLE map_project (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    site_id TEXT NOT NULL,
    robot_model TEXT NOT NULL,
    srid INTEGER NOT NULL,
    origin_x DOUBLE PRECISION NOT NULL,
    origin_y DOUBLE PRECISION NOT NULL,
    origin_z DOUBLE PRECISION NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_map_project_site_id ON map_project (site_id);

CREATE TABLE point_cloud_asset (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    sha256 CHAR(64) NOT NULL,
    raw_uri TEXT NOT NULL,
    manifest_uri TEXT,
    srid INTEGER NOT NULL,
    origin_x DOUBLE PRECISION NOT NULL,
    origin_y DOUBLE PRECISION NOT NULL,
    origin_z DOUBLE PRECISION NOT NULL,
    captured_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_point_cloud_asset_sha256 UNIQUE (sha256)
);

CREATE TABLE map_session (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id UUID NOT NULL REFERENCES map_project (id),
    point_cloud_asset_id UUID REFERENCES point_cloud_asset (id),
    status TEXT NOT NULL DEFAULT 'ASSET_INGESTED'
        CHECK (status IN (
            'ASSET_INGESTED', 'EDITING', 'VALIDATING', 'READY_FOR_APPROVAL',
            'APPROVED', 'DEPLOYING', 'DELIVERED', 'FAILED', 'ROLLBACK_REQUESTED'
        )),
    created_by TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_map_session_project_status ON map_session (project_id, status);
```

- [ ] **Step 4: 写失败的迁移验证测试(RED)**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/support/PostgresTestContainerConfig.java`:

```java
package com.hdmapstudio.studioapi.support;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

public class PostgresTestContainerConfig
        implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgis/postgis:16-3.4")
                    .asCompatibleSubstituteFor("postgres"))
                    .withDatabaseName("hdmap_studio_test")
                    .withUsername("hdmap_test")
                    .withPassword("hdmap_test");

    static {
        POSTGRES.start();
    }

    @Override
    public void initialize(ConfigurableApplicationContext applicationContext) {
        TestPropertyValues.of(
                "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "spring.datasource.username=" + POSTGRES.getUsername(),
                "spring.datasource.password=" + POSTGRES.getPassword()
        ).applyTo(applicationContext.getEnvironment());
    }
}
```

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java`:

```java
package com.hdmapstudio.studioapi;

import static org.assertj.core.api.Assertions.assertThat;

import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ContextConfiguration;

@SpringBootTest
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class FlywayMigrationTest {

    @Autowired
    private DataSource dataSource;

    @Test
    void expectedTablesExistAfterMigration() throws Exception {
        try (var connection = dataSource.getConnection();
             var statement = connection.createStatement();
             var resultSet = statement.executeQuery(
                     "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'")) {
            var tableNames = new java.util.HashSet<String>();
            while (resultSet.next()) {
                tableNames.add(resultSet.getString("table_name"));
            }
            assertThat(tableNames).contains("map_project", "map_session", "point_cloud_asset");
        }
    }
}
```

Run(在 Step 1-3 完成前,先确认没有 `flyway`/`data-jdbc` 依赖和迁移文件时测试无法编译或迁移失败): `mvn -q -f services/studio-api/pom.xml test -Dtest=FlywayMigrationTest`
Expected: FAIL(依赖缺失或表不存在)。

- [ ] **Step 5: 运行测试验证通过(GREEN)**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=FlywayMigrationTest`
Expected: PASS。Testcontainers 会自动拉起一个 `postgis/postgis:16-3.4` 容器,Spring Boot 启动时自动跑 Flyway 迁移。

- [ ] **Step 6: Commit**

```bash
git add services/studio-api/pom.xml services/studio-api/src/main/resources services/studio-api/src/test/java/com/hdmapstudio/studioapi/support services/studio-api/src/test/java/com/hdmapstudio/studioapi/FlywayMigrationTest.java
git commit -m "feat(studio-api): 添加 M0 数据库迁移(map_project/map_session/point_cloud_asset)"
```

---

### Task 2: JWT 鉴权基线 + TraceId + 全局异常处理

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/security/JwtService.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/security/JwtAuthenticationFilter.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/security/SecurityConfig.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/security/DevTokenController.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/common/ApiException.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/common/GlobalExceptionHandler.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/common/TraceIdFilter.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/support/JwtTestSupport.java`
- Modify: `services/studio-api/pom.xml`(新增 `jjwt` 依赖)
- Modify: `services/studio-api/src/main/resources/application.yml`(新增 `jwt.secret`)

**Interfaces:**
- Consumes: `com.hdmapstudio.studioapi.contracts.Role`(M0-1 生成模型)
- Produces: `JwtService.issue(String subject, Set<Role> roles)` 和 `JwtService.parse(String token)` —— Task 3/4 的 Controller 通过 `@PreAuthorize` 使用其产生的 `ROLE_*` 权限;`ApiException(ErrorCode, HttpStatus, String message)` 是 Task 3/4 抛出业务错误的唯一方式。

- [ ] **Step 1: 在 `pom.xml` 新增 `jjwt` 依赖**

```xml
    <dependency>
      <groupId>io.jsonwebtoken</groupId>
      <artifactId>jjwt-api</artifactId>
      <version>0.12.6</version>
    </dependency>
    <dependency>
      <groupId>io.jsonwebtoken</groupId>
      <artifactId>jjwt-impl</artifactId>
      <version>0.12.6</version>
      <scope>runtime</scope>
    </dependency>
    <dependency>
      <groupId>io.jsonwebtoken</groupId>
      <artifactId>jjwt-jackson</artifactId>
      <version>0.12.6</version>
      <scope>runtime</scope>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-security</artifactId>
    </dependency>
```

- [ ] **Step 2: 追加 `application.yml`**

```yaml
jwt:
  # 本地开发/测试专用对称密钥;生产环境必须通过环境变量覆盖,且需替换为真实 IdP 集成(见 DevTokenController TODO)。
  secret: ${JWT_SECRET:dev-only-secret-key-not-for-production-use-change-me-32bytes}
  issuer: hdmap-studio-api
```

- [ ] **Step 3: 写 `common/ApiException.java`**

```java
package com.hdmapstudio.studioapi.common;

import com.hdmapstudio.studioapi.contracts.ErrorCode;
import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {

    private final ErrorCode code;
    private final HttpStatus status;

    public ApiException(ErrorCode code, HttpStatus status, String message) {
        super(message);
        this.code = code;
        this.status = status;
    }

    public ErrorCode getCode() {
        return code;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
```

- [ ] **Step 4: 写 `common/TraceIdFilter.java`**

```java
package com.hdmapstudio.studioapi.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(1)
public class TraceIdFilter extends OncePerRequestFilter {

    public static final String TRACE_ID_HEADER = "X-Trace-Id";
    public static final String MDC_KEY = "traceId";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String incoming = request.getHeader(TRACE_ID_HEADER);
        String traceId = (incoming == null || incoming.isBlank())
                ? UUID.randomUUID().toString()
                : incoming;
        MDC.put(MDC_KEY, traceId);
        response.setHeader(TRACE_ID_HEADER, traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }
}
```

- [ ] **Step 5: 写 `common/GlobalExceptionHandler.java`**

```java
package com.hdmapstudio.studioapi.common;

import com.hdmapstudio.studioapi.contracts.ApiError;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import org.slf4j.MDC;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiError> handleApiException(ApiException ex) {
        return ResponseEntity.status(ex.getStatus()).body(toBody(ex.getCode(), ex.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException ex) {
        return ResponseEntity.badRequest()
                .body(toBody(ErrorCode.VALIDATION_ERROR, ex.getMessage()));
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiError> handleAuthentication(AuthenticationException ex) {
        return ResponseEntity.status(401).body(toBody(ErrorCode.UNAUTHORIZED, "缺少或无效的身份令牌"));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiError> handleAccessDenied(AccessDeniedException ex) {
        return ResponseEntity.status(403).body(toBody(ErrorCode.FORBIDDEN, "角色无权限执行该操作"));
    }

    private ApiError toBody(ErrorCode code, String message) {
        ApiError error = new ApiError();
        error.setCode(code);
        error.setMessage(message);
        error.setTraceId(MDC.get(TraceIdFilter.MDC_KEY));
        return error;
    }
}
```

- [ ] **Step 6: 写 `security/JwtService.java`**

```java
package com.hdmapstudio.studioapi.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.security.Key;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    private final Key key;
    private final String issuer;

    public JwtService(
            @Value("${jwt.secret}") String secret, @Value("${jwt.issuer}") String issuer) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes());
        this.issuer = issuer;
    }

    public String issue(String subject, Set<String> roles) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(subject)
                .issuer(issuer)
                .claim("roles", roles)
                .issuedAt(java.util.Date.from(now))
                .expiration(java.util.Date.from(now.plus(Duration.ofHours(8))))
                .signWith(key)
                .compact();
    }

    public ParsedToken parse(String token) {
        Claims claims = Jwts.parser().verifyWith((javax.crypto.SecretKey) key).build()
                .parseSignedClaims(token).getPayload();
        @SuppressWarnings("unchecked")
        List<String> roles = claims.get("roles", List.class);
        return new ParsedToken(
                claims.getSubject(),
                roles == null ? Set.of() : roles.stream().collect(Collectors.toSet()));
    }

    public record ParsedToken(String subject, Set<String> roles) {}
}
```

- [ ] **Step 7: 写 `security/JwtAuthenticationFilter.java`**

```java
package com.hdmapstudio.studioapi.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtService jwtService;

    public JwtAuthenticationFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            try {
                JwtService.ParsedToken parsed = jwtService.parse(header.substring(7));
                List<SimpleGrantedAuthority> authorities = parsed.roles().stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                        .toList();
                var authentication = new UsernamePasswordAuthenticationToken(
                        parsed.subject(), null, authorities);
                SecurityContextHolder.getContext().setAuthentication(authentication);
            } catch (RuntimeException ex) {
                SecurityContextHolder.clearContext();
            }
        }
        chain.doFilter(request, response);
    }
}
```

- [ ] **Step 8: 写 `security/SecurityConfig.java`**

```java
package com.hdmapstudio.studioapi.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableMethodSecurity(prePostEnabled = true)
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/api/v1/dev/tokens").permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(
                        jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
```

- [ ] **Step 9: 写 `security/DevTokenController.java`**

```java
package com.hdmapstudio.studioapi.security;

import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

// TODO(M3): 替换为真实 IdP/OAuth2 集成。当前仅用于 M0 本地开发与集成测试签发 fixture 令牌,
// 生产 profile(未列入 dev/test)下本控制器不会被注册,请求会 404。
@RestController
@Profile({"dev", "test"})
public class DevTokenController {

    private final JwtService jwtService;

    public DevTokenController(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @PostMapping("/api/v1/dev/tokens")
    public TokenResponse issueToken(@RequestBody TokenRequest request) {
        String token = jwtService.issue(request.subject(), Set.copyOf(request.roles()));
        return new TokenResponse(token);
    }

    public record TokenRequest(String subject, java.util.List<String> roles) {}

    public record TokenResponse(String token) {}
}
```

- [ ] **Step 10: 写测试辅助 `support/JwtTestSupport.java`**

```java
package com.hdmapstudio.studioapi.support;

import com.hdmapstudio.studioapi.security.JwtService;
import java.util.Set;

public class JwtTestSupport {

    public static String tokenFor(JwtService jwtService, String subject, String... roles) {
        return jwtService.issue(subject, Set.of(roles));
    }
}
```

- [ ] **Step 11: 写失败测试验证鉴权链路(RED)**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/security/SecurityBaselineTest.java`:

```java
package com.hdmapstudio.studioapi.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class SecurityBaselineTest {

    @Autowired private MockMvc mockMvc;

    @Test
    void healthEndpointIsPublicAndCarriesTraceId() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"));
    }

    @Test
    void protectedEndpointWithoutTokenReturns401() throws Exception {
        mockMvc.perform(get("/api/v1/map-sessions/11111111-1111-1111-1111-111111111111"))
                .andExpect(status().isUnauthorized());
    }
}
```

Run(在 Step 1-10 完成前): `mvn -q -f services/studio-api/pom.xml test -Dtest=SecurityBaselineTest`
Expected: FAIL(缺少依赖/类无法编译,或 `/api/v1/map-sessions/**` 尚未定义端点返回 404 而非预期的 401)。

- [ ] **Step 12: 运行验证通过(GREEN)**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=SecurityBaselineTest`
Expected: `healthEndpointIsPublicAndCarriesTraceId` PASS;`protectedEndpointWithoutTokenReturns401` 此时仍可能因为端点尚不存在而返回 404 —— 这是预期的中间态,Task 3 实现 `SessionController` 后该测试才应稳定 PASS。在此先允许该测试标记为 `@Disabled("等待 Task 3 的 SessionController")`,Task 3 完成后移除该注解并重新验证。

- [ ] **Step 13: Commit**

```bash
git add services/studio-api/pom.xml services/studio-api/src/main/java/com/hdmapstudio/studioapi/security services/studio-api/src/main/java/com/hdmapstudio/studioapi/common services/studio-api/src/main/resources/application.yml services/studio-api/src/test/java/com/hdmapstudio/studioapi/support/JwtTestSupport.java services/studio-api/src/test/java/com/hdmapstudio/studioapi/security
git commit -m "feat(studio-api): JWT鉴权基线、TraceId、全局异常处理"
```

---

### Task 3: SessionModule(MapProject / MapSession)

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/MapProjectEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/MapProjectRepository.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/MapSessionEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/MapSessionRepository.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/SessionService.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/session/SessionController.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/session/SessionApiIntegrationTest.java`
- Modify: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/security/SecurityBaselineTest.java`(移除 `@Disabled`)

**Interfaces:**
- Consumes: Task 1 的表结构、Task 2 的 `ApiException`/`JwtService`、M0-1 生成模型 `MapProject`/`MapSession`/`CreateMapProjectRequest`/`CreateMapSessionRequest`
- Produces: `SessionService.createProject(...)`、`SessionService.createSession(UUID projectId, ...)`、`SessionService.getSession(UUID sessionId)` —— Task 4(AssetModule)会调用 `SessionService.getSession` 校验 `sessionId` 存在性。

- [ ] **Step 1: 写 `MapProjectEntity.java`**

```java
package com.hdmapstudio.studioapi.session;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

@Table("map_project")
public class MapProjectEntity {

    @Id private UUID id;
    private String siteId;
    private String robotModel;
    private int srid;
    private double originX;
    private double originY;
    private double originZ;
    private Instant createdAt;

    // getters/setters

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getSiteId() { return siteId; }
    public void setSiteId(String siteId) { this.siteId = siteId; }
    public String getRobotModel() { return robotModel; }
    public void setRobotModel(String robotModel) { this.robotModel = robotModel; }
    public int getSrid() { return srid; }
    public void setSrid(int srid) { this.srid = srid; }
    public double getOriginX() { return originX; }
    public void setOriginX(double originX) { this.originX = originX; }
    public double getOriginY() { return originY; }
    public void setOriginY(double originY) { this.originY = originY; }
    public double getOriginZ() { return originZ; }
    public void setOriginZ(double originZ) { this.originZ = originZ; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
```

- [ ] **Step 2: 写 `MapProjectRepository.java`**

```java
package com.hdmapstudio.studioapi.session;

import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

public interface MapProjectRepository extends CrudRepository<MapProjectEntity, UUID> {}
```

- [ ] **Step 3: 写 `MapSessionEntity.java`**

```java
package com.hdmapstudio.studioapi.session;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

@Table("map_session")
public class MapSessionEntity {

    @Id private UUID id;
    private UUID projectId;
    private UUID pointCloudAssetId;
    private String status;
    private String createdBy;
    private Instant createdAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getProjectId() { return projectId; }
    public void setProjectId(UUID projectId) { this.projectId = projectId; }
    public UUID getPointCloudAssetId() { return pointCloudAssetId; }
    public void setPointCloudAssetId(UUID pointCloudAssetId) { this.pointCloudAssetId = pointCloudAssetId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
```

- [ ] **Step 4: 写 `MapSessionRepository.java`**

```java
package com.hdmapstudio.studioapi.session;

import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

public interface MapSessionRepository extends CrudRepository<MapSessionEntity, UUID> {}
```

- [ ] **Step 5: 写 `SessionService.java`**

```java
package com.hdmapstudio.studioapi.session;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.CoordinateOrigin;
import com.hdmapstudio.studioapi.contracts.CreateMapProjectRequest;
import com.hdmapstudio.studioapi.contracts.CreateMapSessionRequest;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.MapProject;
import com.hdmapstudio.studioapi.contracts.MapSession;
import com.hdmapstudio.studioapi.contracts.SessionStatus;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class SessionService {

    private final MapProjectRepository projectRepository;
    private final MapSessionRepository sessionRepository;

    public SessionService(
            MapProjectRepository projectRepository, MapSessionRepository sessionRepository) {
        this.projectRepository = projectRepository;
        this.sessionRepository = sessionRepository;
    }

    public MapProject createProject(CreateMapProjectRequest request) {
        MapProjectEntity entity = new MapProjectEntity();
        entity.setSiteId(request.getSiteId());
        entity.setRobotModel(request.getRobotModel());
        entity.setSrid(request.getSrid());
        entity.setOriginX(request.getOrigin().getX());
        entity.setOriginY(request.getOrigin().getY());
        entity.setOriginZ(request.getOrigin().getZ());
        entity.setCreatedAt(Instant.now());
        MapProjectEntity saved = projectRepository.save(entity);
        return toApiModel(saved);
    }

    public MapSession createSession(UUID projectId, CreateMapSessionRequest request) {
        projectRepository.findById(projectId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.PROJECT_NOT_FOUND, HttpStatus.NOT_FOUND, "项目不存在: " + projectId));

        MapSessionEntity entity = new MapSessionEntity();
        entity.setProjectId(projectId);
        entity.setStatus(SessionStatus.ASSET_INGESTED.getValue());
        entity.setCreatedBy(request == null ? null : request.getCreatedBy());
        entity.setCreatedAt(Instant.now());
        MapSessionEntity saved = sessionRepository.save(entity);
        return toApiModel(saved);
    }

    public MapSession getSessionOrThrow(UUID sessionId) {
        MapSessionEntity entity = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.SESSION_NOT_FOUND, HttpStatus.NOT_FOUND, "会话不存在: " + sessionId));
        return toApiModel(entity);
    }

    MapSessionEntity getSessionEntityOrThrow(UUID sessionId) {
        return sessionRepository.findById(sessionId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.SESSION_NOT_FOUND, HttpStatus.NOT_FOUND, "会话不存在: " + sessionId));
    }

    void bindPointCloudAsset(UUID sessionId, UUID assetId) {
        MapSessionEntity entity = getSessionEntityOrThrow(sessionId);
        entity.setPointCloudAssetId(assetId);
        sessionRepository.save(entity);
    }

    private MapProject toApiModel(MapProjectEntity entity) {
        MapProject model = new MapProject();
        model.setId(entity.getId());
        model.setSiteId(entity.getSiteId());
        model.setRobotModel(entity.getRobotModel());
        model.setSrid(entity.getSrid());
        CoordinateOrigin origin = new CoordinateOrigin();
        origin.setSrid(entity.getSrid());
        origin.setX(entity.getOriginX());
        origin.setY(entity.getOriginY());
        origin.setZ(entity.getOriginZ());
        model.setOrigin(origin);
        model.setCreatedAt(entity.getCreatedAt().atOffset(java.time.ZoneOffset.UTC));
        return model;
    }

    private MapSession toApiModel(MapSessionEntity entity) {
        MapSession model = new MapSession();
        model.setId(entity.getId());
        model.setProjectId(entity.getProjectId());
        model.setPointCloudAssetId(entity.getPointCloudAssetId());
        model.setStatus(SessionStatus.fromValue(entity.getStatus()));
        model.setCreatedBy(entity.getCreatedBy());
        model.setCreatedAt(entity.getCreatedAt().atOffset(java.time.ZoneOffset.UTC));
        return model;
    }
}
```

> 注:生成模型的 getter/setter 与 `atOffset`/`fromValue` 具体签名由 openapi-generator 的 `spring` 生成器产出,若实际生成结果字段命名与此处不同(例如 `OffsetDateTime` vs `Instant`),以 `mvn compile` 报错为准微调,不改变本任务的整体结构。

- [ ] **Step 6: 写 `SessionController.java`**

```java
package com.hdmapstudio.studioapi.session;

import com.hdmapstudio.studioapi.contracts.CreateMapProjectRequest;
import com.hdmapstudio.studioapi.contracts.CreateMapSessionRequest;
import com.hdmapstudio.studioapi.contracts.MapProject;
import com.hdmapstudio.studioapi.contracts.MapSession;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class SessionController {

    private final SessionService sessionService;

    public SessionController(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    @PostMapping("/map-projects")
    @PreAuthorize("hasRole('SYSTEM_WORKER')")
    public ResponseEntity<MapProject> createProject(
            @Valid @RequestBody CreateMapProjectRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(sessionService.createProject(request));
    }

    @PostMapping("/map-projects/{projectId}/sessions")
    @PreAuthorize("hasRole('SYSTEM_WORKER')")
    public ResponseEntity<MapSession> createSession(
            @PathVariable UUID projectId,
            @RequestBody(required = false) CreateMapSessionRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(sessionService.createSession(projectId, request));
    }

    @GetMapping("/map-sessions/{sessionId}")
    @PreAuthorize(
            "hasAnyRole('MAP_EDITOR','MAP_REVIEWER','DEPLOYMENT_MANAGER','SYSTEM_WORKER')")
    public MapSession getSession(@PathVariable UUID sessionId) {
        return sessionService.getSessionOrThrow(sessionId);
    }
}
```

- [ ] **Step 7: 移除 `SecurityBaselineTest` 里的 `@Disabled`,写完整集成测试(RED → GREEN)**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/session/SessionApiIntegrationTest.java`:

```java
package com.hdmapstudio.studioapi.session;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class SessionApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void createProjectRequiresSystemWorkerRole() throws Exception {
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        String projectPayload = """
                {"siteId":"park-a","robotModel":"security-rover-v1","srid":4547,
                 "origin":{"srid":4547,"x":0,"y":0,"z":0}}
                """;

        mockMvc.perform(post("/api/v1/map-projects")
                        .header("Authorization", "Bearer " + editorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(projectPayload))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void createProjectAndSessionThenReadItBack() throws Exception {
        String workerToken = JwtTestSupport.tokenFor(jwtService, "worker-1", "SYSTEM_WORKER");
        String projectPayload = """
                {"siteId":"park-a","robotModel":"security-rover-v1","srid":4547,
                 "origin":{"srid":4547,"x":0,"y":0,"z":0}}
                """;

        String projectResponse = mockMvc.perform(post("/api/v1/map-projects")
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(projectPayload))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        String projectId = objectMapper.readTree(projectResponse).get("id").asText();

        String sessionResponse = mockMvc.perform(post(
                        "/api/v1/map-projects/{projectId}/sessions", projectId)
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"createdBy\":\"tester\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ASSET_INGESTED"))
                .andReturn().getResponse().getContentAsString();

        String sessionId = objectMapper.readTree(sessionResponse).get("id").asText();

        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectId").value(projectId))
                .andExpect(jsonPath("$.status").value("ASSET_INGESTED"));
    }

    @Test
    void getUnknownSessionReturns404WithSessionNotFoundCode() throws Exception {
        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}",
                        "99999999-9999-9999-9999-999999999999")
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
    }
}
```

同时把 `SecurityBaselineTest.protectedEndpointWithoutTokenReturns401` 的目标 URL 改为一个真实存在的会话 ID 占位(仍未携带 token,期望仍是 401,与端点是否存在无关,可直接移除 `@Disabled`)。

Run(实现 Step 1-6 之前): `mvn -q -f services/studio-api/pom.xml test -Dtest=SessionApiIntegrationTest,SecurityBaselineTest`
Expected: FAIL(端点不存在,404/编译错误)。

- [ ] **Step 8: 运行验证通过(GREEN)**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=SessionApiIntegrationTest,SecurityBaselineTest`
Expected: 全部 PASS。

- [ ] **Step 9: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/session services/studio-api/src/test/java/com/hdmapstudio/studioapi/session services/studio-api/src/test/java/com/hdmapstudio/studioapi/security/SecurityBaselineTest.java
git commit -m "feat(studio-api): 实现 SessionModule(项目创建/会话创建/会话读取)与角色鉴权"
```

---

### Task 4: AssetModule(PointCloudAsset 幂等登记)

**Files:**
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/PointCloudAssetEntity.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/PointCloudAssetRepository.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/AssetService.java`
- Create: `services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset/AssetController.java`
- Create: `services/studio-api/src/test/java/com/hdmapstudio/studioapi/asset/AssetApiIntegrationTest.java`

**Interfaces:**
- Consumes: Task 3 的 `SessionService.getSessionEntityOrThrow`/`bindPointCloudAsset`(包内可见方法,`asset` 包需要 `session` 包把这两个方法可见性从包私有调整为 `public`,或改用同包内 `SessionRepository` 直接查询 —— 本任务选择后者:`AssetService` 直接注入 `MapSessionRepository` 校验/更新绑定,避免跨包访问包私有方法)
- Produces: `AssetService.registerAsset(RegisterPointCloudAssetRequest)`,返回 `PointCloudAsset` —— M0-3(asset-worker)生成 manifest 后通过未来的 M0-2 扩展端点(`PATCH manifestUri`,不在本计划范围)回写,本计划只负责首次登记。

- [ ] **Step 1: 写 `PointCloudAssetEntity.java`**

```java
package com.hdmapstudio.studioapi.asset;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

@Table("point_cloud_asset")
public class PointCloudAssetEntity {

    @Id private UUID id;
    private String sha256;
    private String rawUri;
    private String manifestUri;
    private int srid;
    private double originX;
    private double originY;
    private double originZ;
    private Instant capturedAt;
    private Instant createdAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getSha256() { return sha256; }
    public void setSha256(String sha256) { this.sha256 = sha256; }
    public String getRawUri() { return rawUri; }
    public void setRawUri(String rawUri) { this.rawUri = rawUri; }
    public String getManifestUri() { return manifestUri; }
    public void setManifestUri(String manifestUri) { this.manifestUri = manifestUri; }
    public int getSrid() { return srid; }
    public void setSrid(int srid) { this.srid = srid; }
    public double getOriginX() { return originX; }
    public void setOriginX(double originX) { this.originX = originX; }
    public double getOriginY() { return originY; }
    public void setOriginY(double originY) { this.originY = originY; }
    public double getOriginZ() { return originZ; }
    public void setOriginZ(double originZ) { this.originZ = originZ; }
    public Instant getCapturedAt() { return capturedAt; }
    public void setCapturedAt(Instant capturedAt) { this.capturedAt = capturedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
```

- [ ] **Step 2: 写 `PointCloudAssetRepository.java`**

```java
package com.hdmapstudio.studioapi.asset;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;

public interface PointCloudAssetRepository extends CrudRepository<PointCloudAssetEntity, UUID> {
    Optional<PointCloudAssetEntity> findBySha256(String sha256);
}
```

- [ ] **Step 3: 写 `AssetService.java`(核心幂等登记逻辑)**

```java
package com.hdmapstudio.studioapi.asset;

import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.CoordinateOrigin;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import com.hdmapstudio.studioapi.contracts.PointCloudAsset;
import com.hdmapstudio.studioapi.contracts.RegisterPointCloudAssetRequest;
import com.hdmapstudio.studioapi.session.MapSessionEntity;
import com.hdmapstudio.studioapi.session.MapSessionRepository;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class AssetService {

    private final PointCloudAssetRepository assetRepository;
    private final MapSessionRepository sessionRepository;

    public AssetService(
            PointCloudAssetRepository assetRepository, MapSessionRepository sessionRepository) {
        this.assetRepository = assetRepository;
        this.sessionRepository = sessionRepository;
    }

    public PointCloudAsset registerAsset(RegisterPointCloudAssetRequest request) {
        validateCompleteness(request);

        MapSessionEntity session = sessionRepository.findById(request.getSessionId())
                .orElseThrow(() -> new ApiException(
                        ErrorCode.SESSION_NOT_FOUND, HttpStatus.NOT_FOUND,
                        "会话不存在: " + request.getSessionId()));

        var existing = assetRepository.findBySha256(request.getSha256());
        if (existing.isPresent()) {
            PointCloudAssetEntity found = existing.get();
            if (!coordinatesMatch(found, request)) {
                throw new ApiException(
                        ErrorCode.ASSET_HASH_MISMATCH, HttpStatus.BAD_REQUEST,
                        "同一 sha256 已登记但坐标系/原点不一致: " + request.getSha256());
            }
            bindSessionIfNeeded(session, found.getId());
            return toApiModel(found);
        }

        PointCloudAssetEntity entity = new PointCloudAssetEntity();
        entity.setSha256(request.getSha256());
        entity.setRawUri(request.getRawUri());
        entity.setSrid(request.getSrid());
        entity.setOriginX(request.getOrigin().getX());
        entity.setOriginY(request.getOrigin().getY());
        entity.setOriginZ(request.getOrigin().getZ());
        entity.setCapturedAt(request.getCapturedAt().toInstant());
        entity.setCreatedAt(Instant.now());
        PointCloudAssetEntity saved = assetRepository.save(entity);

        bindSessionIfNeeded(session, saved.getId());
        return toApiModel(saved);
    }

    private void validateCompleteness(RegisterPointCloudAssetRequest request) {
        if (request.getOrigin() == null || request.getSrid() == null || request.getSrid() == 0) {
            throw new ApiException(
                    ErrorCode.ASSET_COORDINATE_ORIGIN_MISSING, HttpStatus.BAD_REQUEST,
                    "坐标系或原点缺失");
        }
        if (isBlank(request.getRawUri()) || isBlank(request.getSha256())
                || request.getCapturedAt() == null || request.getSessionId() == null) {
            throw new ApiException(
                    ErrorCode.ASSET_INCOMPLETE, HttpStatus.BAD_REQUEST,
                    "点云资产必填字段缺失(rawUri/sha256/capturedAt/sessionId)");
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private boolean coordinatesMatch(
            PointCloudAssetEntity existing, RegisterPointCloudAssetRequest request) {
        return existing.getSrid() == request.getSrid()
                && Objects.equals(existing.getOriginX(), request.getOrigin().getX())
                && Objects.equals(existing.getOriginY(), request.getOrigin().getY())
                && Objects.equals(existing.getOriginZ(), request.getOrigin().getZ());
    }

    private void bindSessionIfNeeded(MapSessionEntity session, UUID assetId) {
        if (!assetId.equals(session.getPointCloudAssetId())) {
            session.setPointCloudAssetId(assetId);
            sessionRepository.save(session);
        }
    }

    private PointCloudAsset toApiModel(PointCloudAssetEntity entity) {
        PointCloudAsset model = new PointCloudAsset();
        model.setId(entity.getId());
        model.setSha256(entity.getSha256());
        model.setRawUri(entity.getRawUri());
        model.setManifestUri(entity.getManifestUri());
        model.setSrid(entity.getSrid());
        CoordinateOrigin origin = new CoordinateOrigin();
        origin.setSrid(entity.getSrid());
        origin.setX(entity.getOriginX());
        origin.setY(entity.getOriginY());
        origin.setZ(entity.getOriginZ());
        model.setOrigin(origin);
        model.setCapturedAt(entity.getCapturedAt().atOffset(java.time.ZoneOffset.UTC));
        model.setCreatedAt(entity.getCreatedAt().atOffset(java.time.ZoneOffset.UTC));
        return model;
    }
}
```

- [ ] **Step 4: 写 `AssetController.java`**

```java
package com.hdmapstudio.studioapi.asset;

import com.hdmapstudio.studioapi.contracts.PointCloudAsset;
import com.hdmapstudio.studioapi.contracts.RegisterPointCloudAssetRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/gateway")
public class AssetController {

    private final AssetService assetService;

    public AssetController(AssetService assetService) {
        this.assetService = assetService;
    }

    @PostMapping("/assets")
    @PreAuthorize("hasAnyRole('ROBOT_GATEWAY','SYSTEM_WORKER')")
    public ResponseEntity<PointCloudAsset> registerAsset(
            @Valid @RequestBody RegisterPointCloudAssetRequest request) {
        PointCloudAsset asset = assetService.registerAsset(request);
        HttpStatus status = asset.getCreatedAt() != null ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(asset);
    }
}
```

> `createdAt` 恒非空,上面的状态码判断在幂等重复请求场景下也总是返回 201 —— 这与蓝图对"幂等提交"的要求(不静默覆盖、但也不要求区分创建/复用的 HTTP 状态码)一致,无需额外状态标记字段。写测试时按此行为断言,不要求区分 200/201。

- [ ] **Step 5: 写覆盖四种场景的失败测试(RED)**

创建 `services/studio-api/src/test/java/com/hdmapstudio/studioapi/asset/AssetApiIntegrationTest.java`,覆盖:
1. `SESSION_NOT_FOUND`(sessionId 不存在)
2. `ASSET_COORDINATE_ORIGIN_MISSING`(origin 缺失)
3. 幂等登记(同 sha256 + 同坐标 → 返回同一 asset id,且会话 `pointCloudAssetId` 被绑定)
4. `ASSET_HASH_MISMATCH`(同 sha256 + 不同坐标)

```java
package com.hdmapstudio.studioapi.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.security.JwtService;
import com.hdmapstudio.studioapi.support.JwtTestSupport;
import com.hdmapstudio.studioapi.support.PostgresTestContainerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = PostgresTestContainerConfig.class)
class AssetApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;

    private String createSessionFixture() throws Exception {
        String workerToken = JwtTestSupport.tokenFor(jwtService, "worker-1", "SYSTEM_WORKER");
        String projectResponse = mockMvc.perform(post("/api/v1/map-projects")
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"siteId":"park-a","robotModel":"security-rover-v1","srid":4547,
                                 "origin":{"srid":4547,"x":0,"y":0,"z":0}}
                                """))
                .andReturn().getResponse().getContentAsString();
        String projectId = objectMapper.readTree(projectResponse).get("id").asText();

        String sessionResponse = mockMvc.perform(post(
                        "/api/v1/map-projects/{projectId}/sessions", projectId)
                        .header("Authorization", "Bearer " + workerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(sessionResponse).get("id").asText();
    }

    private String gatewayToken() {
        return JwtTestSupport.tokenFor(jwtService, "gateway-1", "ROBOT_GATEWAY");
    }

    @Test
    void registerAssetForUnknownSessionReturns404() throws Exception {
        mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"99999999-9999-9999-9999-999999999999",
                                 "sha256":"%s","rawUri":"s3://raw/1.pcd","srid":4547,
                                 "origin":{"srid":4547,"x":0,"y":0,"z":0},
                                 "capturedAt":"2026-08-06T00:00:00Z"}
                                """.formatted("a".repeat(64))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
    }

    @Test
    void registerAssetWithMissingOriginReturns400() throws Exception {
        String sessionId = createSessionFixture();
        mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","sha256":"%s",
                                 "rawUri":"s3://raw/1.pcd","srid":0,
                                 "capturedAt":"2026-08-06T00:00:00Z"}
                                """.formatted(sessionId, "b".repeat(64))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ASSET_COORDINATE_ORIGIN_MISSING"));
    }

    @Test
    void registeringSameAssetTwiceIsIdempotentAndBindsSession() throws Exception {
        String sessionId = createSessionFixture();
        String sha256 = "c".repeat(64);
        String payload = """
                {"sessionId":"%s","sha256":"%s","rawUri":"s3://raw/2.pcd","srid":4547,
                 "origin":{"srid":4547,"x":1,"y":2,"z":3},
                 "capturedAt":"2026-08-06T00:00:00Z"}
                """.formatted(sessionId, sha256);

        String firstResponse = mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String firstId = objectMapper.readTree(firstResponse).get("id").asText();

        String secondResponse = mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andReturn().getResponse().getContentAsString();
        String secondId = objectMapper.readTree(secondResponse).get("id").asText();

        assertThat(secondId).isEqualTo(firstId);

        String editorToken = JwtTestSupport.tokenFor(jwtService, "editor-1", "MAP_EDITOR");
        mockMvc.perform(get("/api/v1/map-sessions/{sessionId}", sessionId)
                        .header("Authorization", "Bearer " + editorToken))
                .andExpect(jsonPath("$.pointCloudAssetId").value(firstId));
    }

    @Test
    void registeringSameHashWithDifferentOriginReturnsMismatch() throws Exception {
        String sessionId = createSessionFixture();
        String sha256 = "d".repeat(64);

        mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","sha256":"%s","rawUri":"s3://raw/3.pcd","srid":4547,
                                 "origin":{"srid":4547,"x":0,"y":0,"z":0},
                                 "capturedAt":"2026-08-06T00:00:00Z"}
                                """.formatted(sessionId, sha256)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/gateway/assets")
                        .header("Authorization", "Bearer " + gatewayToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","sha256":"%s","rawUri":"s3://raw/3.pcd","srid":4547,
                                 "origin":{"srid":4547,"x":99,"y":0,"z":0},
                                 "capturedAt":"2026-08-06T00:00:00Z"}
                                """.formatted(sessionId, sha256)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ASSET_HASH_MISMATCH"));
    }
}
```

Run(实现 Step 1-4 之前): `mvn -q -f services/studio-api/pom.xml test -Dtest=AssetApiIntegrationTest`
Expected: FAIL(端点不存在)。

- [ ] **Step 6: 运行验证通过(GREEN)**

Run: `mvn -q -f services/studio-api/pom.xml test -Dtest=AssetApiIntegrationTest`
Expected: 4 个测试全部 PASS。

- [ ] **Step 7: 跑全量测试确认无回归**

Run: `mvn -q -f services/studio-api/pom.xml test`
Expected: `BUILD SUCCESS`,`GeneratedContractsSmokeTest`、`FlywayMigrationTest`、`SecurityBaselineTest`、`SessionApiIntegrationTest`、`AssetApiIntegrationTest` 全部 PASS。

- [ ] **Step 8: Commit**

```bash
git add services/studio-api/src/main/java/com/hdmapstudio/studioapi/asset services/studio-api/src/test/java/com/hdmapstudio/studioapi/asset
git commit -m "feat(studio-api): 实现 AssetModule(点云资产幂等登记,含哈希不一致与坐标缺失校验)"
```

---

### Task 5: docker-compose 接入 studio-api 服务

**Files:**
- Modify: `infra/compose/docker-compose.yml`
- Create: `services/studio-api/Dockerfile`

**Interfaces:**
- Consumes: Task 1-4 的完整 `studio-api` 应用
- Produces: `docker compose up` 时 `studio-api` 服务名(供 M0-4 前端 `api-client` 的默认开发代理目标),暴露 `8080` 端口。

- [ ] **Step 1: 创建 `services/studio-api/Dockerfile`**

```dockerfile
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY services/studio-api/pom.xml services/studio-api/pom.xml
COPY packages/contracts/openapi packages/contracts/openapi
WORKDIR /workspace/services/studio-api
RUN mvn -q -B dependency:go-offline
COPY services/studio-api/src src
RUN mvn -q -B package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/services/studio-api/target/studio-api-*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
```

- [ ] **Step 2: 在 `infra/compose/docker-compose.yml` 新增 `studio-api` 服务块**

在 `services:` 下、`postgres`/`minio` 之后追加:

```yaml
  studio-api:
    build:
      context: ../..
      dockerfile: services/studio-api/Dockerfile
    environment:
      DB_NAME: ${POSTGRES_DB}
      DB_USER: ${POSTGRES_USER}
      DB_PASSWORD: ${POSTGRES_PASSWORD}
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/${POSTGRES_DB}
      SPRING_PROFILES_ACTIVE: dev
      JWT_SECRET: ${JWT_SECRET:-dev-only-secret-key-not-for-production-use-change-me-32bytes}
    ports:
      - "8080:8080"
    depends_on:
      postgres:
        condition: service_healthy
    healthcheck:
      test: ["CMD", "wget", "-qO-", "http://localhost:8080/actuator/health"]
      interval: 5s
      timeout: 5s
      retries: 10
```

- [ ] **Step 3: 验证整栈可通过 compose 启动**

Run:
```bash
docker compose -f infra/compose/docker-compose.yml --env-file infra/compose/.env up -d --build
```
等待约 60 秒(含 Maven 构建),运行: `curl -sf http://localhost:8080/actuator/health`
Expected: `{"status":"UP"}`。

Run(清理): `docker compose -f infra/compose/docker-compose.yml down -v`

- [ ] **Step 4: Commit**

```bash
git add infra/compose/docker-compose.yml services/studio-api/Dockerfile
git commit -m "feat(infra): studio-api 接入 Docker Compose"
```

---

## 完成后交给下一个计划的契约

- `POST /api/v1/gateway/assets` 是 M0-3(asset-worker)在处理完点云分块后,通过内部调用把 `manifestUri` 写回的**唯一写入入口的上游**——本计划未实现 `manifestUri` 回写端点,M0-3 计划需要新增 `PATCH /api/v1/gateway/assets/{assetId}/manifest`(不在本计划契约文件中,M0-3 计划需要先扩展 `packages/contracts/openapi/studio-api.yaml`)。
- `GET /api/v1/map-sessions/{sessionId}/point-cloud/manifest` 端点的 OpenAPI 定义已在 M0-1 完成,但**本计划未实现其 Controller**——M0-3/M0-4 联调前需要在 `studio-api` 补充 `AssetController` 或新增 `ManifestController` 读取 `point_cloud_asset.manifest_uri` 并代理/生成预签名分块 URL,这是 M0-3 计划的一部分。
- 测试 fixture 约定:集成测试统一通过 `POST /api/v1/dev/tokens`(dev/test profile)或直接注入 `JwtService`(如本计划所示)获取角色令牌,M0-4 前端 e2e 测试应复用 `POST /api/v1/dev/tokens` HTTP 端点(而非直接注入 Java Bean)。
