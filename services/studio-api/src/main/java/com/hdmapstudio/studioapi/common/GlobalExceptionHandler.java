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

/**
 * 全局异常处理:将各类异常统一序列化为 contracts 定义的 {@link ApiError}。
 *
 * <p>所有响应体都通过 {@link #toBody(ErrorCode, String)} 构造,
 * 从 {@link TraceIdFilter} 写入的 MDC 取 traceId,确保客户端能凭 traceId
 * 查阅服务端日志,实现可审计的失败回溯。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 业务异常:按 ApiException 自带的状态码与 ErrorCode 返回。 */
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiError> handleApiException(ApiException ex) {
        return ResponseEntity.status(ex.getStatus()).body(toBody(ex.getCode(), ex.getMessage()));
    }

    /** 参数校验失败:统一 400 + VALIDATION_ERROR。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException ex) {
        return ResponseEntity.badRequest()
                .body(toBody(ErrorCode.VALIDATION_ERROR, ex.getMessage()));
    }

    /** 未认证:Spring Security 在未通过 JWT 校验时抛出,统一 401 + UNAUTHORIZED。 */
    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiError> handleAuthentication(AuthenticationException ex) {
        return ResponseEntity.status(401).body(toBody(ErrorCode.UNAUTHORIZED, "缺少或无效的身份令牌"));
    }

    /** 角色无权限:Spring Security 在 @PreAuthorize 拒绝时抛出,统一 403 + FORBIDDEN。 */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiError> handleAccessDenied(AccessDeniedException ex) {
        return ResponseEntity.status(403).body(toBody(ErrorCode.FORBIDDEN, "角色无权限执行该操作"));
    }

    /**
     * 构造符合 contracts 契约的 ApiError 响应体。
     * traceId 取自 MDC,若 TraceIdFilter 未运行(理论上不会)则为 null。
     */
    private ApiError toBody(ErrorCode code, String message) {
        ApiError error = new ApiError();
        error.setCode(code);
        error.setMessage(message);
        error.setTraceId(MDC.get(TraceIdFilter.MDC_KEY));
        return error;
    }
}
