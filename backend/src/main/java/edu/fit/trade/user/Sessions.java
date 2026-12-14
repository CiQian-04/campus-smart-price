package edu.fit.trade.user;

import edu.fit.trade.common.ApiException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.time.Duration;
import java.util.*;

@Service
public class Sessions {
    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private static final DefaultRedisScript<Long> INCREMENT = new DefaultRedisScript<>(
            "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],ARGV[1]) end; return n", Long.class);

    public Sessions(JdbcTemplate db, StringRedisTemplate redis) {
        this.db = db;
        this.redis = redis;
    }

    public record Account(long id, int role, int authStatus, long epoch) {}
    private record Token(String access, String refresh, String owner) {}

    public Account account(long id) {
        var users = db.query("SELECT id,role,auth_status,session_epoch,status FROM t_user WHERE id=?",
                (rs,i) -> rs.getInt("status") == 0 ? new Account(rs.getLong(1),rs.getInt(2),rs.getInt(3),rs.getLong(4)) : null, id);
        if (users.isEmpty()) throw unauthorized("账号不存在");
        if (users.get(0) == null) throw new ApiException(HttpStatus.UNAUTHORIZED,20003,"账号已停用");
        return users.get(0);
    }

    public Account require(String authorization) {
        return validate(read(accessKey(authorization), false));
    }

    public Account admin(String authorization) {
        Account account = require(authorization);
        if (account.role != 1) throw new ApiException(HttpStatus.FORBIDDEN,60001,"需要管理员权限");
        return account;
    }

    public Map<String,Object> issue(Account account) {
        String access = UUID.randomUUID().toString();
        String refresh = UUID.randomUUID().toString();
        String owner = account.id + ":" + account.epoch;
        redis.opsForValue().set("session:access:" + access, access + "|" + refresh + "|" + owner, Duration.ofHours(2));
        redis.opsForValue().set("session:refresh:" + refresh, access + "|" + refresh + "|" + owner, Duration.ofDays(7));
        return Map.of("token",access,"accessToken",access,"refreshToken",refresh,"expiresIn",7200,"userId",account.id);
    }

    public Map<String,Object> refresh(String refresh) {
        if (refresh == null || !refresh.matches("[0-9a-f-]{36}")) throw unauthorized("刷新令牌无效");
        Token token = read("session:refresh:" + refresh, true);
        Account account = validate(token);
        redis.delete("session:access:" + token.access);
        return issue(account);
    }

    public void logout(String authorization) {
        Token token = read(accessKey(authorization), true);
        redis.delete("session:refresh:" + token.refresh);
    }

    public void limit(String scope, String subject, long max, Duration period) {
        Long n = redis.execute(INCREMENT, List.of("limits:" + scope + ":" + subject), Long.toString(period.toSeconds()));
        if (n != null && n > max) throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "操作过于频繁，请稍后重试");
    }

    public void checkLoginFailures(String subject) {
        String failures=redis.opsForValue().get(loginKey(subject));
        if (failures!=null && Long.parseLong(failures)>=10)
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"登录失败次数过多，请稍后重试");
    }

    public void recordLoginFailure(String subject) {
        redis.execute(INCREMENT,List.of(loginKey(subject)),"60");
    }

    public void clearLoginFailures(String subject) {
        redis.delete(loginKey(subject));
    }

    private String loginKey(String subject) { return "limits:login-failure:"+subject; }

    private Account validate(Token token) {
        String[] owner = token.owner.split(":");
        Account account = account(Long.parseLong(owner[0]));
        if (account.epoch != Long.parseLong(owner[1])) throw unauthorized("登录已失效");
        return account;
    }

    private Token read(String key, boolean remove) {
        String raw = remove ? redis.opsForValue().getAndDelete(key) : redis.opsForValue().get(key);
        if (raw == null) throw unauthorized("登录已失效");
        String[] parts = raw.split("\\|");
        return new Token(parts[0], parts[1], parts[2]);
    }

    private String accessKey(String auth) {
        if (auth == null || !auth.matches("Bearer [0-9a-f-]{36}")) throw unauthorized("请先登录");
        return "session:access:" + auth.substring(7);
    }

    private ApiException unauthorized(String message) { return new ApiException(HttpStatus.UNAUTHORIZED, message); }
}
