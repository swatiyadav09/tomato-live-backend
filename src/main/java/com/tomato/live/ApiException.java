package com.tomato.live;
import org.springframework.http.HttpStatus;
class ApiException extends RuntimeException {
 final HttpStatus status;
 ApiException(HttpStatus status,String message){super(message);this.status=status;}
 static ApiException notFound(String m){return new ApiException(HttpStatus.NOT_FOUND,m);}
 static ApiException bad(String m){return new ApiException(HttpStatus.BAD_REQUEST,m);}
 static ApiException conflict(String m){return new ApiException(HttpStatus.CONFLICT,m);}
}
