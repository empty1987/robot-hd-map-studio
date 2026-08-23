package com.hdmapstudio.studioapi.validation;

/** map-worker 调用失败(4xx/5xx/超时/不可达)。约束 6:一律映射为 ValidationRun.status=FAILED(系统故障)。 */
public class MapWorkerCallException extends RuntimeException {
    public MapWorkerCallException(String message, Throwable cause) {
        super(message, cause);
    }
}
