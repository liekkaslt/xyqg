package org.javaup.recovery;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Scraping has a separate machine credential; it never consumes a browser login or visits Redis. */
@Component
@Order(-150)
public class MetricsAccessFilter extends OncePerRequestFilter {
    private final RecoveryProperties props;
    public MetricsAccessFilter(RecoveryProperties props){this.props=props;}
    @Override protected boolean shouldNotFilter(HttpServletRequest request){return !(request.getContextPath()+"/actuator/prometheus").equals(request.getRequestURI());}
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws ServletException,IOException {
        String token=props.getMetricsToken(),supplied=request.getHeader("Authorization");
        if(token==null || token.length()<32){response.setStatus(503);return;}
        if(supplied==null || !MessageDigest.isEqual(("Bearer "+token).getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8))){response.setStatus(401);return;}
        chain.doFilter(request,response);
    }
}
