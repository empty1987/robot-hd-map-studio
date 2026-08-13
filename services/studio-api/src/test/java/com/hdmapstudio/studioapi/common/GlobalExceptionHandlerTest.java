package com.hdmapstudio.studioapi.common;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hdmapstudio.studioapi.contracts.ErrorCode;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GlobalExceptionHandler 的兜底行为测试。
 *
 * <p>用 standalone MockMvc 而不是整个 Spring 上下文:要验证的是"任何未被具体分支
 * 覆盖的异常都会变成 500 + INTERNAL_ERROR",而真实应用里能稳定触发这种异常的路径
 * 恰恰是**没有的**(每条业务路径都已经被显式建模成 ApiException)。硬造一条只为
 * 测试而存在的生产端点是本末倒置,所以这里用测试内部的假控制器直接喂给 handler,
 * 同时挂上真实的 {@link TraceIdFilter},保证 traceId 链路也一并验证。
 *
 * <p>其余分支(ApiException/校验/缺 header/鉴权)已经由各模块的集成测试端到端覆盖。
 */
class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc =
                MockMvcBuilders.standaloneSetup(new ExplodingController())
                        .setControllerAdvice(new GlobalExceptionHandler())
                        .addFilters(new TraceIdFilter())
                        .build();
    }

    @Test
    void unexpectedExceptionBecomes500WithInternalErrorAndTraceId() throws Exception {
        mockMvc.perform(get("/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(ErrorCode.INTERNAL_ERROR.getValue()))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void unexpectedExceptionDoesNotLeakItsOwnMessage() throws Exception {
        // 异常自带的文案里塞了"内部细节"(SQL 片段、类名、路径都属于同一类风险),
        // 响应体必须只给通用消息,细节留在服务端日志里。
        mockMvc.perform(get("/boom"))
                .andExpect(jsonPath("$.message").value("服务端内部错误"));
    }

    @Test
    void apiExceptionDetailsArePropagatedToResponseBody() throws Exception {
        // REVISION_CONFLICT 依赖这条通路把 currentVersion 结构化回传给前端,
        // 这里在 handler 层面独立钉住"details 会被写进响应体"这个契约。
        mockMvc.perform(get("/conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(ErrorCode.REVISION_CONFLICT.getValue()))
                .andExpect(jsonPath("$.details.currentVersion").value(7));
    }

    /** 测试专用控制器:两条路径分别抛出"未建模的意外异常"与"带 details 的业务异常"。 */
    @RestController
    static class ExplodingController {

        @GetMapping("/boom")
        String boom() {
            throw new IllegalStateException(
                    "ERROR: duplicate key value violates unique constraint \"edit_operation_pkey\"");
        }

        @GetMapping("/conflict")
        String conflict() {
            throw new ApiException(
                    ErrorCode.REVISION_CONFLICT,
                    HttpStatus.CONFLICT,
                    "版本已过期",
                    Map.of("currentVersion", 7L));
        }
    }
}
