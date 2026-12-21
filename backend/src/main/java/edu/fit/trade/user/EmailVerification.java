package edu.fit.trade.user;

import edu.fit.trade.common.ApiException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;

@Service
public class EmailVerification {
    private final StringRedisTemplate redis;
    private final ObjectProvider<JavaMailSender> sender;
    private final SecureRandom random=new SecureRandom();
    @Value("${CAMPUS_EMAIL_VERIFY:false}") private boolean enabled;
    @Value("${CAMPUS_EMAIL_DOMAIN:}") private String domain;
    @Value("${spring.mail.username:}") private String from;
    public EmailVerification(StringRedisTemplate redis,ObjectProvider<JavaMailSender> sender) {
        this.redis=redis;this.sender=sender;
    }
    boolean enabled(){return enabled;}
    String domain(){return domain;}
    private String key(String email){
        if(!domain.isBlank()&&!email.toLowerCase(Locale.ROOT).endsWith("@"+domain.toLowerCase(Locale.ROOT)))
            throw new ApiException("请使用 @"+domain+" 邮箱");
        return "signup:"+email.toLowerCase(Locale.ROOT);
    }
    void send(String email,String ip){
        if(!enabled||sender.getIfAvailable()==null||from.isBlank()) throw new ApiException("邮件服务未配置");
        String key=key(email);
        String rate="signup:rate:"+ip;
        Long count=redis.opsForValue().increment(rate);
        if(Long.valueOf(1).equals(count)) redis.expire(rate,Duration.ofMinutes(10));
        if(count==null||count>12||!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key+":wait","1",Duration.ofSeconds(60))))
            throw new ApiException("请求过于频繁，请稍后再试");
        String code=Integer.toString(100000+random.nextInt(900000));
        SimpleMailMessage mail=new SimpleMailMessage();
        mail.setFrom(from);mail.setTo(email);mail.setSubject("校园交易平台注册验证");
        mail.setText("本次注册验证码为 "+code+"，5 分钟有效。请勿转发。");
        sender.getObject().send(mail);
        redis.opsForValue().set(key,code,Duration.ofMinutes(5));
        redis.delete(key+":attempts");
    }
    private static final DefaultRedisScript<Long> CHECK=new DefaultRedisScript<>("""
        local code=redis.call('GET',KEYS[1])
        if not code then return 0 end
        if code==ARGV[1] then redis.call('DEL',KEYS[1],KEYS[2]); return 1 end
        local n=redis.call('INCR',KEYS[2])
        redis.call('EXPIRE',KEYS[2],300)
        if n>=5 then redis.call('DEL',KEYS[1]) end
        return 0
        """,Long.class);
    void verify(String email,String code){
        if(!enabled) return;
        String key=key(email);
        if(code==null||!code.matches("[0-9]{6}")||!Long.valueOf(1).equals(redis.execute(CHECK,List.of(key,key+":attempts"),code)))
            throw new ApiException("验证码无效或已过期");
    }
}
