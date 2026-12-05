package com.tpcoworkhub.config;

import com.tpcoworkhub.common.Result;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

/** Maps oversized multipart uploads globally to HTTP 413 with Cache-Control: no-store. */
@RestControllerAdvice
public class FeedbackExceptionHandler {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<Void>> handleMaxUploadSize(MaxUploadSizeExceededException error) {
        return response(HttpStatus.PAYLOAD_TOO_LARGE, "上传附件超过大小限制");
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<Result<Void>> handleMultipart(MultipartException error) {
        for (Throwable c = error; c != null; c = c.getCause()) {
            String name = c.getClass().getSimpleName();
            if (c instanceof MaxUploadSizeExceededException
                    || name.contains("SizeLimitExceeded") || name.contains("FileSizeLimitExceeded") || name.contains("SizeException")) {
                return response(HttpStatus.PAYLOAD_TOO_LARGE, "上传附件超过大小限制");
            }
        }
        return response(HttpStatus.BAD_REQUEST, "无效的文件上传请求");
    }

    private static ResponseEntity<Result<Void>> response(HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(Result.error(status.value(), message));
    }
}
