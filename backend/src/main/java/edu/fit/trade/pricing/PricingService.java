package edu.fit.trade.pricing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.fit.trade.common.ApiException;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.core.ParameterizedTypeReference;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Statement;
import java.time.*;
import java.util.*;

@Service
public class PricingService {
    private final JdbcTemplate db;
    private final RestClient http;
    private final ObjectMapper json;
    private final StringRedisTemplate redis;
    private final String url;
    private volatile String pricingGeneration = "offline";

    public PricingService(JdbcTemplate db, RestClient http,ObjectMapper json,StringRedisTemplate redis,@Value("${pricing.url}") String url) {
        this.db=db; this.http=http; this.json=json; this.redis=redis; this.url=url;
    }
    private static final double[] CONDITION={0,.85,.72,.58,.42,.30};
    private static final double[] SEASON={0,1.05,1,.98,.92};
    private static final Map<Long,Double> DECAY=Map.of(1L,.55,2L,.70,3L,.60,4L,.50,5L,.40);
    public record Quote(Map<String,Object> features,Map<String,Object> result) {}

    @Scheduled(fixedDelayString="${pricing.version-check-ms:15000}")
    public void refreshGeneration() {
        try {
            var health=http.get().uri(url+"/health").retrieve().body(new ParameterizedTypeReference<Map<String,Object>>(){});
            pricingGeneration=health==null?"offline":Objects.toString(health.get("modelVersion"),"baseline");
        } catch (RestClientException e) {
            pricingGeneration="offline";
        }
    }

    public Quote estimate(Map<String,Object> raw) {
        long category=integer(raw,"category_id","categoryId",null,1,Integer.MAX_VALUE);
        int condition=integer(raw,"condition_lvl","conditionLevel",null,1,5);
        int months=integer(raw,"used_months","usedMonths",0,0,240);
        int accessories=integer(raw,"accessories","accessories",2,0,2);
        Object warranty=read(raw,"in_warranty","inWarranty",false);
        if (!(warranty instanceof Boolean)) throw new ApiException("inWarranty 必须是布尔值");
        Double original=price(read(raw,"original_price","originalPrice",null));
        if (db.queryForObject("SELECT COUNT(*) FROM t_category WHERE id=?",Integer.class,category)==0)
            throw new ApiException("品类不存在");
        Map<String,Object> facts=market(category);
        Double median=number(facts.get("category_median"));
        if (original==null && median==null) throw new ApiException("请填写原价，该品类没有可用的成交中位数");
        int month=integer(raw,"publish_month","publishMonth",LocalDate.now(ZoneId.of("Asia/Shanghai")).getMonthValue(),1,12);
        String title=Objects.toString(raw.get("title"),"");
        String desc=Objects.toString(raw.get("description"),"");
        String brand=Objects.toString(raw.get("brand"),"");
        if(title.length()>80||brand.length()>32||desc.length()>5000) throw new ApiException("商品信息过长");
        Map<String,Object> feature=new LinkedHashMap<>(facts);
        feature.put("category_id",category); feature.put("condition_lvl",condition);
        feature.put("original_price",original); feature.put("used_months",months);
        feature.put("accessories",accessories); feature.put("in_warranty",warranty); feature.put("publish_month",month);
        feature.put("title",title); feature.put("description",desc); feature.put("brand",brand);
        feature.put("campus",Objects.toString(raw.get("campus"),""));
        feature.put("has_photo",Boolean.TRUE.equals(raw.get("has_photo")));
        double anchor=original==null?median:original;
        var candidates=db.queryForList("""
                SELECT i.id item_id,i.title,i.description,i.condition_lvl,i.status,
                  COALESCE((SELECT o.deal_price FROM t_order o WHERE o.item_id=i.id AND o.status=30 ORDER BY o.id DESC LIMIT 1),i.price) price
                FROM t_item i WHERE i.category_id=? AND i.status IN(1,3) AND ABS(i.condition_lvl-?)<=2
                AND i.id<>? ORDER BY ABS(i.condition_lvl-?),i.updated_at DESC LIMIT 60
                """,category,condition,read(raw,"item_id","itemId",0),condition);
        feature.put("candidates",candidates.stream().filter(c->{
            double candidate=((Number)c.get("price")).doubleValue();
            double expected=baseline(anchor,original==null,category,condition,months,month);
            return candidate >= expected/3 && candidate <= expected*3;
        }).toList());

        String key="price:quote:v3:"+pricingGeneration+":"+UUID.nameUUIDFromBytes(encode(feature).getBytes(StandardCharsets.UTF_8));
        Map<String,Object> result=null;
        try {
            String cached=redis.opsForValue().get(key);
            if(cached!=null) result=json.readValue(cached,new TypeReference<>(){});
        } catch (Exception e) { LoggerFactory.getLogger(getClass()).warn("读取估价缓存失败",e); }
        if(result==null) {
            try {
                result=http.post().uri(url+"/predict").body(feature).retrieve().body(new ParameterizedTypeReference<>(){});
                if(result==null || number(result.get("p50"))==null) throw new RestClientException("定价响应缺少价格");
            } catch (RestClientException e) {
                LoggerFactory.getLogger(getClass()).warn("定价服务不可用，使用规则基线：{}",e.getClass().getSimpleName());
                result=fallback(anchor,original==null,category,condition,months,month);
            }
            try {
                if (!"java-fallback".equals(result.get("model_version")))
                    redis.opsForValue().set(key,encode(result),Duration.ofHours(6));
            } catch (RuntimeException e) { LoggerFactory.getLogger(getClass()).warn("写入估价缓存失败",e); }
        }
        var snapshot=new LinkedHashMap<>(feature);
        snapshot.remove("candidates");
        return new Quote(snapshot,result);
    }

    private Map<String,Object> market(long category) {
        String key="price:market:v2:"+category;
        try {
            String cached=redis.opsForValue().get(key);
            if(cached!=null) return json.readValue(cached,new TypeReference<>(){});
        } catch(Exception e) { LoggerFactory.getLogger(getClass()).warn("读取品类统计缓存失败",e); }
        var values=db.queryForList("""
                SELECT o.deal_price FROM t_order o JOIN t_item i ON i.id=o.item_id
                WHERE o.status=30 AND i.category_id=? AND o.updated_at>=NOW()-INTERVAL 90 DAY ORDER BY o.deal_price
                """,BigDecimal.class,category);
        Map<String,Object> stats=new LinkedHashMap<>();
        if(!values.isEmpty()) {
            stats.put("category_median",quantile(values,.5));
            stats.put("cat_p25_price",quantile(values,.25));
            stats.put("cat_p75_price",quantile(values,.75));
        }
        stats.put("cat_onsale_cnt",db.queryForObject("SELECT COUNT(*) FROM t_item WHERE category_id=? AND status=1",Integer.class,category));
        stats.put("cat_deal_cnt_30d",db.queryForObject("""
                SELECT COUNT(*) FROM t_order o JOIN t_item i ON i.id=o.item_id WHERE i.category_id=? AND o.status=30
                AND o.updated_at>=NOW()-INTERVAL 30 DAY
                """,Integer.class,category));
        try { redis.opsForValue().set(key,encode(stats),Duration.ofHours(1)); }
        catch (RuntimeException e) { LoggerFactory.getLogger(getClass()).warn("写入品类统计缓存失败",e); }
        return stats;
    }

    private double quantile(List<BigDecimal> values,double probability) {
        double pos=(values.size()-1)*probability;
        int lower=(int)pos, upper=(int)Math.ceil(pos);
        return values.get(lower).doubleValue()+(pos-lower)*(values.get(upper).doubleValue()-values.get(lower).doubleValue());
    }

    private double baseline(double anchor,boolean missing,long category,int condition,int months,int month) {
        int phase=switch(month) {case 2,3,9,10->1; case 1,6,12->3; case 5,7->4; default->2;};
        return Math.max(.01,anchor*(missing?1:Math.exp(-DECAY.getOrDefault(category,.55)*months/12))*CONDITION[condition]*SEASON[phase]);
    }

    private Map<String,Object> fallback(double anchor,boolean missing,long category,int condition,int months,int month) {
        double mid=baseline(anchor,missing,category,condition,months,month);
        return Map.of("p10",round(mid*.7),"p50",round(mid),"p90",round(mid*1.3),"source","baseline",
                "model_version","java-fallback","fallback_reason","定价服务不可用",
                "reasons",List.of(Map.of("name","成色系数","direction","down","impact",Math.round((CONDITION[condition]-1)*100)+"%")),
                "similar_items",List.of());
    }

    public long save(long user,Long item,Quote q) {
        var r=q.result;
        var key=new GeneratedKeyHolder();
        db.update(c->{
            var statement=c.prepareStatement("INSERT INTO t_price_quote(item_id,user_id,feature_json,p10,p50,p90,source,model_version) VALUES(?,?,?,?,?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS);
            statement.setObject(1,item); statement.setLong(2,user); statement.setString(3,encode(q.features));
            statement.setObject(4,r.get("p10")); statement.setObject(5,r.get("p50")); statement.setObject(6,r.get("p90"));
            statement.setString(7,r.get("source").toString()); statement.setObject(8,r.get("model_version"));
            return statement;
        },key);
        if ("model".equals(r.get("source"))) {
            db.update("INSERT IGNORE INTO t_model_version(version,sample_size,metrics) VALUES(?,?,?)",
                    r.get("model_version"),Objects.requireNonNullElse(r.get("sample_size"),0),encode(r.getOrDefault("metrics",Map.of())));
        }
        return key.getKey().longValue();
    }

    public Map<String,Object> owned(long id,long user) {
        var rows=db.queryForList("SELECT * FROM t_price_quote WHERE id=? AND user_id=?",id,user);
        if(rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"估价记录不存在");
        return rows.get(0);
    }

    public Map<String,Object> response(Quote quote,Long quoteId,long elapsed) {
        var r=new LinkedHashMap<>(quote.result);
        r.put("quoteId",quoteId); r.put("modelVersion",r.get("model_version")); r.put("factors",r.get("reasons"));
        r.put("similarItems",r.get("similar_items")); r.put("currency","CNY"); r.put("elapsedMs",elapsed);
        double mid=((Number)r.get("p50")).doubleValue();
        double width=(((Number)r.get("p90")).doubleValue()-((Number)r.get("p10")).doubleValue())/mid;
        r.put("confidence","baseline".equals(r.get("source"))?.5:Math.max(0,Math.min(1,1-width/2)));
        return r;
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException("估价数据序列化失败",e); }
    }
    private Object read(Map<String,Object> raw,String name,String alias,Object defaultValue) {
        return raw.containsKey(name)?raw.get(name):raw.getOrDefault(alias,defaultValue);
    }
    private int integer(Map<String,Object> raw,String name,String alias,Integer defaultValue,int min,int max) {
        Double v=number(read(raw,name,alias,defaultValue));
        if(v==null||v!=Math.rint(v)||v<min||v>max) throw new ApiException(name+" 必须为 "+min+" 至 "+max+" 的整数");
        return v.intValue();
    }
    private Double price(Object value) {
        if (value==null) return null;
        Double v=number(value);
        if(v==null || v<.01 || v>99999999.99) throw new ApiException("originalPrice 必须大于零且在有效范围内");
        return v;
    }
    private Double number(Object value) {
        return value instanceof Number n && Double.isFinite(n.doubleValue()) ? n.doubleValue() : null;
    }
    private double round(double value) { return Math.max(.01,Math.round(value*100)/100.0); }
}
