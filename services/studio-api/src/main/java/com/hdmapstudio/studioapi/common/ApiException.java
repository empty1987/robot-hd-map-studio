package com.hdmapstudio.studioapi.common;

import com.hdmapstudio.studioapi.contracts.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * 业务层抛出的统一异常类型。
 *
 * <p>携带 contracts 中定义的 {@link ErrorCode}、HTTP 状态码以及面向调用方的消息,
 * 由 {@link GlobalExceptionHandler} 统一捕获并序列化为符合契约的 {@code ApiError}。
 * 字段标记为 final,保证异常一旦构造即不可变,便于审计追溯。
 */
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
