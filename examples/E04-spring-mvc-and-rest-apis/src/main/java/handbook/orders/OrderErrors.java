package handbook.orders;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class OrderErrors extends ResponseEntityExceptionHandler {
    @ExceptionHandler(OrderStore.Duplicate.class)
    ProblemDetail duplicate() {
        return problem(HttpStatus.CONFLICT, "Duplicate reference", "duplicate_reference");
    }

    @ExceptionHandler(OrderStore.Missing.class)
    ProblemDetail missing() {
        return problem(HttpStatus.NOT_FOUND, "Order unavailable", "order_missing");
    }

    private ProblemDetail problem(HttpStatus status, String detail, String code) {
        var body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setProperty("code", code);
        return body;
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (status.value() == 400) {
            String code = switch (ex) {
                case MethodArgumentNotValidException ignored -> "invalid_body";
                case HandlerMethodValidationException ignored -> "invalid_parameter";
                case org.springframework.http.converter.HttpMessageNotReadableException ignored ->
                        "unreadable_body";
                default -> "bad_request";
            };
            body = problem(HttpStatus.BAD_REQUEST, "Check the request values", code);
        }
        return super.handleExceptionInternal(ex, body, headers, status, request);
    }
}
