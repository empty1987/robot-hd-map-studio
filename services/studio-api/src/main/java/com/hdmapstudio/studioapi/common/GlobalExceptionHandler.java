package com.hdmapstudio.studioapi.common;

import com.hdmapstudio.studioapi.contracts.ApiError;
import com.hdmapstudio.studioapi.contracts.ErrorCode;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 全局异常处理:将各类异常统一序列化为 contracts 定义的 {@link ApiError}。
 *
 * <p>所有响应体都通过 {@link #toBody(ErrorCode, String, Map)} 构造,
 * 从 {@link TraceIdFilter} 写入的 MDC 取 traceId,确保客户端能凭 traceId
 * 查阅服务端日志,实现可审计的失败回溯。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 业务异常:按 ApiException 自带的状态码与 ErrorCode 返回,并透传结构化 details。 */
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiError> handleApiException(ApiException ex) {
        return ResponseEntity.status(ex.getStatus())
                .body(toBody(ex.getCode(), ex.getMessage(), ex.getDetails()));
    }

    /**
     * 参数校验失败(Bean Validation,如 @Valid 请求体字段为空):统一 400 + VALIDATION_ERROR。
     * 不回传 ex.getMessage() —— 它由 {@code MethodArgumentNotValidException} 拼接了
     * 完整方法签名(含类名、包路径)与每个 FieldError 的内部错误码,同样属于内部细节泄露。
     * 改为把失败字段名结构化写入 details.invalidFields,客户端仍能定位问题字段。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException ex) {
        log.warn("参数校验失败: {}", ex.getMessage());
        List<String> invalidFields =
                ex.getFieldErrors().stream().map(FieldError::getField).toList();
        return ResponseEntity.badRequest()
                .body(
                        toBody(
                                ErrorCode.VALIDATION_ERROR,
                                "请求参数校验失败",
                                Map.of("invalidFields", invalidFields)));
    }

    /**
     * 请求体无法解析(坏 JSON、类型不匹配、空 body):统一 400 + VALIDATION_ERROR。
     * 不回传 ex.getMessage() —— 它会暴露内部类名与包路径。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleUnreadableBody(HttpMessageNotReadableException ex) {
        log.warn("请求体解析失败: {}", ex.getMessage());
        return ResponseEntity.badRequest()
                .body(toBody(ErrorCode.VALIDATION_ERROR, "请求体格式错误或为空", null));
    }

    /**
     * 缺失必填请求头(如 X-Lock-Token):统一 400 + VALIDATION_ERROR。
     * 本类此前没有这个兜底(M0 阶段没有端点用到必填 header),M1-1 引入
     * X-Lock-Token 后第一次会触发——不补的话会穿透到 Spring 默认错误页,
     * 响应体不是契约里的 ApiError 形状。
     */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiError> handleMissingHeader(MissingRequestHeaderException ex) {
        return ResponseEntity.badRequest()
                .body(toBody(ErrorCode.VALIDATION_ERROR, "缺少必填请求头: " + ex.getHeaderName(), null));
    }

    /**
     * 路径变量/请求头类型转换失败(如 X-Lock-Token 传了非 UUID 字符串):
     * 统一 400 + VALIDATION_ERROR,同样是为了避免穿透到 Spring 默认错误页。
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return ResponseEntity.badRequest()
                .body(toBody(ErrorCode.VALIDATION_ERROR, "参数格式错误: " + ex.getName(), null));
    }

    /** 未认证:Spring Security 在未通过 JWT 校验时抛出,统一 401 + UNAUTHORIZED。 */
    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiError> handleAuthentication(AuthenticationException ex) {
        return ResponseEntity.status(401).body(toBody(ErrorCode.UNAUTHORIZED, "缺少或无效的身份令牌", null));
    }

    /** 角色无权限:Spring Security 在 @PreAuthorize 拒绝时抛出,统一 403 + FORBIDDEN。 */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiError> handleAccessDenied(AccessDeniedException ex) {
        return ResponseEntity.status(403).body(toBody(ErrorCode.FORBIDDEN, "角色无权限执行该操作", null));
    }

    /**
     * 兜底:任何未被上面分支覆盖的异常统一 500 + INTERNAL_ERROR。
     *
     * <p>没有这个兜底时,数据库唯一约束冲突、拆箱 NPE 等意外都会返回 Spring 默认
     * 错误体,**逃出契约里的 ApiError 形状**,客户端拿不到 traceId 也解析不了 code。
     *
     * <p>Spring 自己的 {@link ErrorResponse}(404 NoResourceFound、405 方法不允许等)
     * 自带正确的状态码语义,原样抛回交给 Spring 默认解析器,避免把 404 误报成 500。
     *
     * <p>安全要求:异常详情只进服务端日志,响应体不回传 {@code ex.getMessage()},
     * 防止泄露内部类名、SQL 片段或文件路径。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception ex) throws Exception {
        if (ex instanceof ErrorResponse) {
            throw ex;
        }
        log.error("未预期的服务端异常 traceId={}", MDC.get(TraceIdFilter.MDC_KEY), ex);
        return ResponseEntity.status(500).body(toBody(ErrorCode.INTERNAL_ERROR, "服务端内部错误", null));
    }

    /**
     * 构造符合 contracts 契约的 ApiError 响应体。
     * traceId 取自 MDC,若 TraceIdFilter 未运行(理论上不会)则为 null。
     */
    private ApiError toBody(ErrorCode code, String message, Map<String, Object> details) {
        ApiError error = new ApiError();
        error.setCode(code);
        error.setMessage(message);
        error.setTraceId(MDC.get(TraceIdFilter.MDC_KEY));
        if (details != null) {
            error.setDetails(details);
        }
        return error;
    }
}
