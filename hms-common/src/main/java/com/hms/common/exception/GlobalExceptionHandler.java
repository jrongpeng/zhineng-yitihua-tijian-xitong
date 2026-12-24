package com.hms.common.exception;

import com.hms.common.core.BizCode;
import com.hms.common.core.R;
import com.hms.common.util.TraceIdUtil;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

/**
 * 全局异常处理器。BizException 按业务码返回；参数校验400；权限403；未捕获500且不暴露堆栈。
 *
 * @author hms
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 业务异常。
     *
     * @param e       异常
     * @param request 请求
     * @return 返回体
     */
    @ExceptionHandler(BizException.class)
    public ResponseEntity<R<Void>> handleBiz(BizException e, HttpServletRequest request) {
        log.warn("业务异常 uri={} code={} msg={}", request.getRequestURI(), e.getCode(), e.getMessage());
        HttpStatus status = resolveStatus(e.getCode());
        return ResponseEntity.status(status).body(R.fail(e.getCode(), e.getMessage()));
    }

    /**
     * 参数校验异常。
     *
     * @param e 异常
     * @return 返回体
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<R<Void>> handleValid(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage).collect(Collectors.joining("; "));
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(R.fail(BizCode.PARAM_ERROR, msg.isEmpty() ? "参数错误" : msg));
    }

    /**
     * 缺少参数异常。
     *
     * @param e 异常
     * @return 返回体
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<R<Void>> handleMissingParam(MissingServletRequestParameterException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(R.fail(BizCode.PARAM_ERROR, "缺少参数：" + e.getParameterName()));
    }

    /**
     * 兜底异常处理，不暴露堆栈。
     *
     * @param e       异常
     * @param request 请求
     * @return 返回体
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<R<Void>> handleException(Exception e, HttpServletRequest request) {
        log.error("系统异常 uri={} traceId={}", request.getRequestURI(), TraceIdUtil.get(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(R.fail(BizCode.SYSTEM_ERROR, "系统繁忙，请稍后再试"));
    }

    /**
     * 业务码映射 HTTP 状态码。
     *
     * @param code 业务码
     * @return HTTP 状态
     */
    private HttpStatus resolveStatus(String code) {
        if (BizCode.NO_LOGIN.equals(code)) {
            return HttpStatus.UNAUTHORIZED;
        }
        if (BizCode.NO_PERMISSION.equals(code) || BizCode.DATA_SCOPE_DENIED.equals(code)
                || BizCode.FACE_VERIFY_FAIL.equals(code) || BizCode.COMPANY_SCOPE_DENIED.equals(code)) {
            return HttpStatus.FORBIDDEN;
        }
        if (BizCode.PARAM_NOT_FOUND.equals(code)) {
            return HttpStatus.NOT_FOUND;
        }
        if (BizCode.CONFLICT.equals(code)) {
            return HttpStatus.CONFLICT;
        }
        if (code != null && (code.startsWith("1") || code.startsWith("2"))) {
            return HttpStatus.BAD_REQUEST;
        }
        return HttpStatus.OK;
    }
}
