package edu.fit.trade.config;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.UUID;

@Component
public class TraceFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String trace = UUID.randomUUID().toString();
        response.setHeader("X-Trace-Id", trace);
        try (var ignored = MDC.putCloseable("traceId", trace)) {
            chain.doFilter(request, response);
            logger.info(request.getMethod() + " " + request.getRequestURI() + " → " + response.getStatus());
        }
    }
}
