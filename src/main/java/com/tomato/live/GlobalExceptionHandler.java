package com.tomato.live;
import org.springframework.dao.*;
import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import java.time.Instant;
import java.util.*;
@RestControllerAdvice
class GlobalExceptionHandler extends ResponseEntityExceptionHandler {
 @ExceptionHandler(ApiException.class) ResponseEntity<Object> api(ApiException e){return body(e.status,e.getMessage());}
 @ExceptionHandler({DataIntegrityViolationException.class,ConcurrencyFailureException.class})
 ResponseEntity<Object> conflict(Exception e){return body(HttpStatus.CONFLICT,"Concurrent or duplicate request, please retry");}
 @Override protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException e,HttpHeaders h,HttpStatusCode s,WebRequest r){
  List<String> errors=e.getBindingResult().getFieldErrors().stream().map(x->x.getField()+": "+x.getDefaultMessage()).toList();
  return ResponseEntity.badRequest().body(Map.of("timestamp",Instant.now(),"status",400,"error",String.join(", ",errors)));
 }
 @ExceptionHandler(Exception.class) ResponseEntity<Object> other(Exception e){
  logger.error("Unhandled error",e);return body(HttpStatus.INTERNAL_SERVER_ERROR,"Internal server error");
 }
 private ResponseEntity<Object> body(HttpStatus s,String m){return ResponseEntity.status(s).body(Map.of("timestamp",Instant.now(),"status",s.value(),"error",m));}
}
