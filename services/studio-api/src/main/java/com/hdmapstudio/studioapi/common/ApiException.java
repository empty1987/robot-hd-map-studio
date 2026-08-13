package com.hdmapstudio.studioapi.common;

import com.hdmapstudio.studioapi.contracts.ErrorCode;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * 业务层抛出的统一异常类型。
 *
 * <p>携带 contracts 中定义的 {@link ErrorCode}、HTTP 状态码以及面向调用方的消息,
 * 由 {@link GlobalExceptionHandler} 统一捕获并序列化为符合契约的 {@code ApiError}。
 * 字段标记为 final,保证异常一旦构造即不可变,便于审计追溯。
 *
 * <p>{@code details} 对应契约里 {@code ApiError.details} 这个自由格式对象,用于
 * 携带客户端需要**程序化读取**的结构化上下文(例如 REVISION_CONFLICT 要回传当前
 * 实际版本号供前端 rebase)。不要把这类信息只拼进 message —— 那会逼客户端去解析
 * 人类可读的中文文案。
 */
public class ApiException extends RuntimeException {

    private final ErrorCode code;
    private final HttpStatus status;
    private final Map<String, Object> details;

    public ApiException(ErrorCode code, HttpStatus status, String message) {
        this(code, status, message, null);
    }

    public ApiException(
            ErrorCode code, HttpStatus status, String message, Map<String, Object> details) {
        super(message);
        this.code = code;
        this.status = status;
        // 防御性拷贝 + 不可变,保证异常构造后 details 不会被调用方改动
        this.details = details == null ? null : Map.copyOf(details);
    }

    public ErrorCode getCode() {
        return code;
    }

    public HttpStatus getStatus() {
        return status;
    }

    /** 结构化上下文,可能为 null(大多数错误不需要)。 */
    public Map<String, Object> getDetails() {
        return details;
    }
}
