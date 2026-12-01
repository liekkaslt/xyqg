package org.javaup.config;

import jakarta.servlet.http.HttpServletRequest;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.javaup.dto.Result;
import org.javaup.exception.ArgumentError;
import org.javaup.exception.XyqgFrameException;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;
import java.util.stream.Collectors;

/**
 * @description: 异常处理器
 * @author: 阿星不是程序员
 **/
@Slf4j
@RestControllerAdvice
public class WebExceptionAdvice {
    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    public org.springframework.http.ResponseEntity<Result<String>> methodNotAllowed() {
        return org.springframework.http.ResponseEntity.status(405).body(Result.fail("不支持的请求方法"));
    }
    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    public org.springframework.http.ResponseEntity<Result<String>> missingResource() {
        return org.springframework.http.ResponseEntity.status(404).body(Result.fail("资源不存在"));
    }
    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public org.springframework.http.ResponseEntity<Result<String>> status(org.springframework.web.server.ResponseStatusException e) {
        return org.springframework.http.ResponseEntity.status(e.getStatusCode()).body(Result.fail(e.getReason()==null?"请求无法处理":e.getReason()));
    }
    @ExceptionHandler(org.springframework.web.context.request.async.AsyncRequestNotUsableException.class)
    public void disconnectedStream(org.springframework.web.context.request.async.AsyncRequestNotUsableException ignored) { }
    @ExceptionHandler(org.javaup.seckill.RedisReservations.CorruptReservationException.class)
    public Result<String> corruptReservation(org.javaup.seckill.RedisReservations.CorruptReservationException exception) {
        return Result.fail("领取记录正在核对，请稍后查询");
    }
    @ExceptionHandler(org.javaup.toolkit.IdGenerationUnavailableException.class)
    public Result<String> idUnavailable(org.javaup.toolkit.IdGenerationUnavailableException exception) {
        return Result.fail("服务暂时无法生成编号，请稍后重试");
    }

    // Expected cache admission outcomes are counted by the query service, not logged as per-request stack traces.
    @ExceptionHandler(org.javaup.activity.ActivityQueryException.class)
    public Result<String> activityQuery(org.javaup.activity.ActivityQueryException exception) {
        return Result.fail(exception.getMessage());
    }


    /**
     * 业务异常
     * */
    @ExceptionHandler(value = XyqgFrameException.class)
    public Result<String> toolkitExceptionHandler(HttpServletRequest request, XyqgFrameException xyqgFrameException) {
        log.error("业务异常 错误信息 : {} method : {} url : {} query : {} ", xyqgFrameException.getMessage(), request.getMethod(), getRequestUrl(request), getRequestQuery(request), xyqgFrameException);
        return Result.fail( xyqgFrameException.getMessage());
    }
    /**
     * 参数验证异常
     */
    @SneakyThrows
    @ExceptionHandler(value = MethodArgumentNotValidException.class)
    public Result<List<ArgumentError>> validExceptionHandler(HttpServletRequest request, MethodArgumentNotValidException ex) {
        log.error("参数验证异常 错误信息 : {} method : {} url : {} query : {} ", ex.getMessage(), request.getMethod(), getRequestUrl(request), getRequestQuery(request), ex);
        BindingResult bindingResult = ex.getBindingResult();
        List<ArgumentError> argumentErrorList =
                bindingResult.getFieldErrors()
                        .stream()
                        .map(fieldError -> {
                            ArgumentError argumentError = new ArgumentError();
                            argumentError.setArgumentName(fieldError.getField());
                            argumentError.setMessage(fieldError.getDefaultMessage());
                            return argumentError;
                        }).collect(Collectors.toList());
        return Result.fail(argumentErrorList);
    }

    /**
     * 拦截未捕获异常
     */
    @ExceptionHandler(value = Throwable.class)
    public Result<String> defaultErrorHandler(HttpServletRequest request, Throwable throwable) {
        log.error("全局异常 错误信息 : {} method : {} url : {} query : {} ", throwable.getMessage(), request.getMethod(), getRequestUrl(request), getRequestQuery(request), throwable);
        return Result.fail();
    }

    private String getRequestUrl(HttpServletRequest request) {
        return request.getRequestURL().toString();
    }

    private String getRequestQuery(HttpServletRequest request){
        return request.getQueryString();
    }
}
