package com.smlos.core.common;

import org.springframework.http.HttpStatus;

public class BusinessException extends RuntimeException {

    private final HttpStatus status;
    private final int code;
    private final Object data;

    public BusinessException(HttpStatus status, int code, String message) {
        this(status, code, message, null);
    }

    public BusinessException(HttpStatus status, int code, String message, Object data) {
        super(message);
        this.status = status;
        this.code = code;
        this.data = data;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public int getCode() {
        return code;
    }

    public Object getData() {
        return data;
    }

    public static BusinessException badRequest(int code, String message) {
        return new BusinessException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static BusinessException unauthorized(int code, String message) {
        return new BusinessException(HttpStatus.UNAUTHORIZED, code, message);
    }

    public static BusinessException forbidden(int code, String message) {
        return new BusinessException(HttpStatus.FORBIDDEN, code, message);
    }

    public static BusinessException notFound(int code, String message) {
        return new BusinessException(HttpStatus.NOT_FOUND, code, message);
    }

    public static BusinessException conflict(int code, String message) {
        return new BusinessException(HttpStatus.CONFLICT, code, message);
    }

    public static BusinessException conflictWithData(int code, String message, Object data) {
        return new BusinessException(HttpStatus.CONFLICT, code, message, data);
    }

    public static BusinessException tooManyRequests(int code, String message) {
        return new BusinessException(HttpStatus.TOO_MANY_REQUESTS, code, message);
    }

    public static BusinessException internalError(String message) {
        return new BusinessException(HttpStatus.BAD_GATEWAY, 50200, message);
    }
}
