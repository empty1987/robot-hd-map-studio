package com.hdmapstudio.studioapi.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.asset.AssetService;
import com.hdmapstudio.studioapi.asset.ManifestService;
import com.hdmapstudio.studioapi.feature.FeatureService;
import com.hdmapstudio.studioapi.revision.RevisionService;
import com.hdmapstudio.studioapi.session.SessionService;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * ValidationService 单元测试(M2-3 TX2 兜底)。
 *
 * <p>聚焦 TX2 兜底 try/catch:当 {@code finalizeAsFailed} 内部 {@code txTemplate.execute}
 * 因事务管理器故障抛异常时,外层 catch 应记录日志并 rethrow(不静默吞,不卡 RUNNING)。
 */
@ExtendWith(MockitoExtension.class)
class ValidationServiceTest {

    @Mock private SessionService sessionService;
    @Mock private RevisionService revisionService;
    @Mock private FeatureService featureService;
    @Mock private AssetService assetService;
    @Mock private SnapshotSerializer snapshotSerializer;
    @Mock private RevisionSnapshotRepository snapshotRepository;
    @Mock private ValidationRunRepository runRepository;
    @Mock private ValidationIssueRepository issueRepository;
    @Mock private ObjectMapper objectMapper;
    @Mock private MapWorkerClient mapWorkerClient;
    @Mock private ManifestService manifestService;
    @Mock private PlatformTransactionManager txManager;

    private ValidationService service;
    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void setUp() {
        service = new ValidationService(
                sessionService, revisionService, featureService,
                assetService, snapshotSerializer, snapshotRepository,
                runRepository, issueRepository, objectMapper,
                mapWorkerClient, manifestService, txManager);

        // 挂载 ListAppender 捕获 ValidationService 日志
        Logger logger = (Logger) LoggerFactory.getLogger(ValidationService.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        logger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        Logger logger = (Logger) LoggerFactory.getLogger(ValidationService.class);
        logger.detachAppender(logAppender);
        logAppender.stop();
    }

    @Test
    void runToCompletion_logsAndRethrowsOnTx2Failure() {
        // 场景:buildWorkerRequest 失败(run 不存在)→ 触发 finalizeAsFailed
        // → txTemplate.execute 调 txManager.getTransaction 抛异常(TX2 提交故障)→ 异常逃逸
        // M3 清理:外层 try/catch 应记录"校验运行异常"日志并 rethrow(Step 6 实现)
        UUID runId = UUID.randomUUID();

        // buildWorkerRequest 第一步就失败:run 不存在 → ApiException → 第一层 catch → finalizeAsFailed
        when(runRepository.findById(runId)).thenReturn(Optional.empty());

        // TX2 故障:事务管理器 getTransaction 抛异常 → txTemplate.execute 传播
        when(txManager.getTransaction(any()))
                .thenThrow(new CannotCreateTransactionException("DB 连接断开"));

        // 异常必须传播(rethrow,不静默吞)——无论 Step 6 前后都抛
        assertThatThrownBy(() -> service.runToCompletion(runId))
                .isInstanceOf(CannotCreateTransactionException.class);

        // M3 清理守卫:Step 6 外层 catch 应记录 "校验运行异常" 日志
        // RED:Step 6 实现前无此日志 → 断言失败;GREEN:Step 6 实现后有此日志 → 断言通过
        assertThat(logAppender.list)
                .anyMatch(event -> event.getFormattedMessage().contains("校验运行异常"));
    }
}
