package edu.fit.trade.config;

import edu.fit.trade.common.OpsMetrics;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.UUID;

@Component
public class TraceFilter extends OncePerRequestFilter {
    private final OpsMetrics metrics;
    public TraceFilter(OpsMetrics metrics) { this.metrics=metrics; }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String trace = UUID.randomUUID().toString();
        response.setHeader("X-Trace-Id", trace);
        long start=System.nanoTime();
        try (var ignored = MDC.putCloseable("traceId", trace)) {
            int status=500;
            try {
                chain.doFilter(request,response);
                status=response.getStatus();
            } finally {
                metrics.http(status);
                var route=request.getAttribute(org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                logger.info("event=http method="+request.getMethod()+" route="+route+" status="+status
                        +" elapsedMs="+(System.nanoTime()-start)/1_000_000);
            }
        }
    }
}
