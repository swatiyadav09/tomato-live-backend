package com.tomato.live;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.web.filter.GenericFilterBean;

@Configuration
class SecurityConfig {
 @Bean PasswordEncoder passwordEncoder(){return new BCryptPasswordEncoder();}
 @Bean SecurityFilterChain filterChain(HttpSecurity http,JwtFilter jwt,@Value("${app.security.enforce-roles:false}") boolean roles) throws Exception {
  return http.csrf(c->c.disable()).headers(h->h.frameOptions(f->f.sameOrigin()))
   .sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
   .authorizeHttpRequests(a->{a.requestMatchers("/api/auth/**","/actuator/health/**","/docs","/swagger-ui/**","/v3/api-docs/**","/h2-console/**","/error").permitAll();
     if(roles){
      a.requestMatchers(HttpMethod.POST,"/api/orders").hasAnyRole("CUSTOMER","ADMIN")
       .requestMatchers(HttpMethod.POST,"/api/orders/*/status").hasAnyRole("RESTAURANT","RIDER","ADMIN")
       .requestMatchers("/api/riders/**").hasAnyRole("RIDER","ADMIN");
     }
     a.anyRequest().authenticated();})
   .exceptionHandling(x->x.authenticationEntryPoint((q,s,e)->s.sendError(401,"Bearer token required")))
   .addFilterBefore(jwt,UsernamePasswordAuthenticationFilter.class).build();
 }
}
@Component
class JwtService {
 private final byte[] secret; private final long expiry;
 JwtService(@Value("${jwt.secret}") String secret,@Value("${jwt.expiration-ms}") long expiry){
  if(secret.getBytes(StandardCharsets.UTF_8).length<32) throw new IllegalArgumentException("JWT_SECRET must be at least 32 bytes");
  this.secret=secret.getBytes(StandardCharsets.UTF_8);this.expiry=expiry;
 }
 String create(String username,String role){
  return Jwts.builder().subject(username).claim("role",role).issuedAt(new java.util.Date())
   .expiration(new java.util.Date(System.currentTimeMillis()+expiry))
   .signWith(Keys.hmacShaKeyFor(secret)).compact();
 }
 String username(String token){return Jwts.parser().verifyWith(Keys.hmacShaKeyFor(secret)).build().parseSignedClaims(token).getPayload().getSubject();}
 String role(String token){return (String)Jwts.parser().verifyWith(Keys.hmacShaKeyFor(secret)).build().parseSignedClaims(token).getPayload().get("role");}
}
@Component
class JwtFilter extends GenericFilterBean {
 private final JwtService jwt;
 JwtFilter(JwtService jwt){this.jwt=jwt;}
 @Override public void doFilter(ServletRequest req,ServletResponse res,FilterChain chain)throws IOException,ServletException{
  HttpServletRequest request=(HttpServletRequest)req; String h=request.getHeader(HttpHeaders.AUTHORIZATION);
  if(h!=null&&h.startsWith("Bearer ")){
   try {String token=h.substring(7);String user=jwt.username(token);String role=jwt.role(token);
    var auth=new UsernamePasswordAuthenticationToken(user,null,List.of(new SimpleGrantedAuthority("ROLE_"+role)));
    SecurityContextHolder.getContext().setAuthentication(auth);
   } catch(Exception e){((HttpServletResponse)res).sendError(401,"Invalid or expired bearer token");return;}
  }
  chain.doFilter(req,res);
 }
}
