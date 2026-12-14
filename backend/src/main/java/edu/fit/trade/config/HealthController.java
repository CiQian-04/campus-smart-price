package edu.fit.trade.config;

import edu.fit.trade.common.ApiException;
import edu.fit.trade.common.ApiResponse;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.Map;

@RestController
public class HealthController {
    private final JdbcTemplate db;
    private final RedisConnectionFactory redis;

    public HealthController(JdbcTemplate db,RedisConnectionFactory redis) {
        this.db=db; this.redis=redis;
    }

    @GetMapping("/api/v1/health/live")
    public ApiResponse<?> live() { return ApiResponse.ok(Map.of("status","up")); }

    @GetMapping("/api/v1/health/ready")
    public ApiResponse<?> ready() {
        try(var connection=redis.getConnection()) {
            db.queryForObject("SELECT COUNT(*) FROM t_price_quality_daily WHERE 1=0",Long.class);
            db.queryForObject("SELECT COUNT(*) FROM t_order_conflict WHERE 1=0",Long.class);
            if(!"PONG".equals(connection.ping())) throw new IllegalStateException("Redis ping failed");
            return ApiResponse.ok(Map.of("status","ready"));
        } catch(RuntimeException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"数据库、迁移或 Redis 尚未就绪");
        }
    }
}
