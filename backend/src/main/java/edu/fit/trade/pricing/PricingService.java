package edu.fit.trade.pricing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.fit.trade.common.ApiException;
import edu.fit.trade.common.OpsMetrics;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.core.ParameterizedTypeReference;

import java.math.BigDecimal;
import java.math.RoundingMode;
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
    private final OpsMetrics metrics;
    private static final String FEATURE_VERSION="campus-price-v2";
    private static final String ELIGIBLE_TRADE="""
            o.status=30 AND o.deal_price>0 AND NOT EXISTS (
                SELECT 1 FROM t_price_feedback f WHERE f.order_id=o.id
                AND (f.feedback_state='anomalous' OR (NOT ? AND f.feedback_state='synthetic'))
            )
            """;
    private static final String INCLUDED_ITEM="""
            (? OR NOT EXISTS (SELECT 1 FROM t_price_quote q WHERE q.item_id=i.id
                AND JSON_UNQUOTE(JSON_EXTRACT(q.feature_json,'$.sample_source'))='synthetic'))
            """;
    private static final org.slf4j.Logger LOG=LoggerFactory.getLogger(PricingService.class);
    private volatile String pricingGeneration = "offline";
    private volatile boolean reloadFailure;

    public PricingService(JdbcTemplate db, RestClient http,ObjectMapper json,StringRedisTemplate redis,OpsMetrics metrics,@Value("${pricing.url}") String url) {
        this.db=db; this.http=http; this.json=json; this.redis=redis; this.url=url; this.metrics=metrics;
    }
    private static final double[] CONDITION={0,.85,.72,.58,.42,.30};
    private static final double[] SEASON={0,1.05,1,.98,.92};
    private static final Map<Long,Double> DECAY=Map.of(1L,.55,2L,.70,3L,.60,4L,.50,5L,.40);
    public record Quote(Map<String,Object> features,Map<String,Object> result) {}
    public record TradeCompleted(long categoryId) {}

    @Scheduled(fixedDelayString="${pricing.version-check-ms:15000}")
    public void refreshGeneration() {
        try {
            var health=http.get().uri(url+"/health").retrieve().body(new ParameterizedTypeReference<Map<String,Object>>(){});
            String state=health==null?"offline":Objects.toString(health.get("modelStatus"),"baseline");
            if(health!=null && !"offline".equals(state)) state+=":"+Objects.toString(health.get("modelVersion"),"baseline");
            if(health!=null && Boolean.TRUE.equals(health.get("demoModel"))) state+=":demo";
            if(!pricingGeneration.equals(state) && state.startsWith("load_error")) {
                metrics.fault("model_load_error");
                LOG.error("event=pricing_model_load_error");
            }
            boolean failed=health!=null && Boolean.TRUE.equals(health.get("lastReloadFailed"));
            if(failed&&!reloadFailure) {
                metrics.fault("model_reload_error");
                LOG.error("event=pricing_model_reload_error");
            }
            reloadFailure=failed;
            pricingGeneration=state;
        } catch (RestClientException e) {
            if(!"offline".equals(pricingGeneration)) LOG.warn("event=pricing_health_unavailable");
            pricingGeneration="offline";
        }
    }

    @Scheduled(fixedDelay=60000)
    public void syncVersions(){
        try {
            var rows=http.get().uri(url+"/versions").retrieve()
                .body(new ParameterizedTypeReference<List<Map<String,Object>>>(){});
            if(rows==null) return;
            for(var row:rows) db.update("""
                INSERT INTO t_model_version(version,sample_size,metrics) VALUES(?,?,?)
                ON DUPLICATE KEY UPDATE metrics=IF(JSON_CONTAINS_PATH(metrics,'one','$.trained_at'),metrics,JSON_MERGE_PATCH(metrics,VALUES(metrics)))
                """,row.get("version"),row.get("sample_size"),encode(row));
        } catch(RestClientException e){LOG.debug("模型版本列表暂不可用");}
    }

    public Map<String,Object> evaluation() {
        try {
            return http.get().uri(url+"/evaluation").retrieve()
                    .body(new ParameterizedTypeReference<Map<String,Object>>(){});
        } catch (RestClientException e) {
            LOG.warn("event=evaluation_unavailable");
            return Map.of("available", false);
        }
    }

    public Quote estimate(Map<String,Object> raw) {
        long start=System.nanoTime();
        long category=integer(raw,"category_id","categoryId",null,1,Integer.MAX_VALUE);
        int condition=integer(raw,"condition_lvl","conditionLevel",null,1,5);
        int months=integer(raw,"used_months","usedMonths",0,0,240);
        int accessories=integer(raw,"accessories","accessories",2,0,2);
        Object warranty=read(raw,"in_warranty","inWarranty",false);
        if (!(warranty instanceof Boolean)) throw invalid("inWarranty 必须是布尔值");
        Double original=price(read(raw,"original_price","originalPrice",null));
        var parents=db.queryForList("SELECT parent_id FROM t_category WHERE id=?",Long.class,category);
        if (parents.isEmpty())
            throw new ApiException(HttpStatus.NOT_FOUND,40003,"估价品类不存在");
        String generation=pricingGeneration;
        boolean demo=generation.endsWith(":demo");
        Map<String,Object> facts=new LinkedHashMap<>(market(category,demo));
        long parent=parents.get(0);
        if(parent>0) {
            if(!facts.containsKey("category_median")) facts.putAll(market(parent,demo));
            facts.put("parent_category_id",parent);
        }
        facts.put("cat_onsale_cnt",db.queryForObject("""
                SELECT COUNT(*) FROM t_item i JOIN t_user u ON u.id=i.seller_id
                WHERE i.category_id=? AND i.status=1 AND u.status=0 AND %s
                """.formatted(INCLUDED_ITEM),Integer.class,category,demo));
        Double median=number(facts.get("category_median"));
        if (original==null && median==null) throw invalid("请填写原价，该品类没有可用的成交中位数");
        double referenceMonths=original==null?((Number)facts.getOrDefault("category_median_used_months",0)).doubleValue():0;
        int month=integer(raw,"publish_month","publishMonth",LocalDate.now(ZoneId.of("Asia/Shanghai")).getMonthValue(),1,12);
        String title=text(raw,"title",80),desc=text(raw,"description",5000),brand=text(raw,"brand",32);
        int itemId=integer(raw,"item_id","itemId",0,0,Integer.MAX_VALUE);
        Object photo=read(raw,"has_photo","hasPhoto",false);
        if(!(photo instanceof Boolean)) throw invalid("hasPhoto 必须是布尔值");
        Map<String,Object> feature=new LinkedHashMap<>(facts);
        feature.put("feature_version",FEATURE_VERSION);
        feature.put("category_id",category); feature.put("condition_lvl",condition);
        feature.put("original_price",original); feature.put("used_months",months);
        feature.put("accessories",accessories); feature.put("in_warranty",warranty); feature.put("publish_month",month);
        feature.put("title",title); feature.put("description",desc); feature.put("brand",brand);
        feature.put("campus",text(raw,"campus",32));
        feature.put("has_photo",photo);
        double anchor=original==null?median:original;
        var candidates=db.queryForList("""
                SELECT item_id,title,description,condition_lvl,status,used_months,price
                FROM (
                    SELECT i.id item_id,i.title,i.description,i.condition_lvl,i.status,i.updated_at,
                      CASE WHEN i.used_months BETWEEN 0 AND 240 THEN i.used_months END used_months,
                      CASE WHEN i.status=1 THEN i.price ELSE (
                          SELECT o.deal_price FROM t_order o WHERE o.item_id=i.id AND %s ORDER BY o.id DESC LIMIT 1
                      ) END price
                    FROM t_item i JOIN t_user u ON u.id=i.seller_id
                    WHERE i.category_id=? AND (i.status=3 OR (i.status=1 AND u.status=0))
                    AND i.id<>? AND i.condition_lvl BETWEEN 1 AND 5 AND %s
                ) recent
                WHERE price>0 ORDER BY updated_at DESC,item_id DESC LIMIT 60
                """.formatted(ELIGIBLE_TRADE,INCLUDED_ITEM),demo,category,itemId,demo);
        feature.put("candidates",candidates);

        String key="price:quote:v9:"+generation+":"+UUID.nameUUIDFromBytes(encode(feature).getBytes(StandardCharsets.UTF_8));
        Map<String,Object> result=null;
        try {
            String cached=redis.opsForValue().get(key);
            if(cached!=null) {
                Map<String,Object> candidate=json.readValue(cached,new TypeReference<>(){});
                if(valid(candidate)) result=candidate;
                else LOG.warn("event=pricing_cached_protocol_error");
            }
        } catch (Exception e) { LoggerFactory.getLogger(getClass()).warn("读取估价缓存失败",e); }
        if(result==null) {
            try {
                result=http.post().uri(url+"/predict")
                        .header("X-Trace-Id",Objects.toString(org.slf4j.MDC.get("traceId"),""))
                        .body(feature).retrieve().body(new ParameterizedTypeReference<>(){});
                if(!valid(result)) throw protocolError();
            } catch(RestClientResponseException e) {
                int status=e.getStatusCode().value();
                if(status==400||status==422) {
                    metrics.fault("upstream_input_rejected");
                    LOG.warn("event=pricing_input_rejected upstreamStatus={}",status);
                    throw invalid("定价服务拒绝了请求参数，请检查品类、原价、成色和使用时长");
                }
                if(status==408||status==429||status>=500) {
                    result=unavailable(anchor,referenceMonths,category,condition,months,month,"upstream_"+status);
                } else {
                    throw protocolError();
                }
            } catch (ResourceAccessException e) {
                result=unavailable(anchor,referenceMonths,category,condition,months,month,"transport");
            } catch (RestClientException e) {
                throw protocolError();
            }
            result=capAtOriginalPrice(result,original);
            try {
                if (!result.containsKey("serviceError"))
                    redis.opsForValue().set(key,encode(result),Duration.ofHours(6));
            } catch (RuntimeException e) { LoggerFactory.getLogger(getClass()).warn("写入估价缓存失败",e); }
        }
        var snapshot=new LinkedHashMap<>(feature);
        snapshot.remove("candidates");
        snapshot.put("candidate_ids",candidates.stream().map(c->c.get("item_id")).toList());
        if(result.get("model_features")!=null) snapshot.put("model_features",result.get("model_features"));
        String source=result.get("source").toString();
        long elapsed=(System.nanoTime()-start)/1_000_000;
        metrics.quote(source,elapsed);
        LOG.info("event=pricing_quote source={} categoryId={} elapsedMs={}",source,category,elapsed);
        if("MODEL_LOAD_FAILED".equals(result.get("serviceError"))||"MODEL_INFERENCE_FAILED".equals(result.get("serviceError"))) {
            String reason=result.get("serviceError").toString();
            metrics.fault(reason);
            LOG.warn("event=pricing_model_fault reason={} source={}",reason,source);
        }
        var enriched=new LinkedHashMap<>(result);
        enriched.put("categoryDeals30d",facts.get("cat_deal_cnt_30d"));
        enriched.put("demoMarket",demo);
        double rate=DECAY.getOrDefault(category,.55);
        enriched.put("report",Map.of("anchor",anchor,"hasOriginal",original!=null,
                "annualDecay",rate,"months",months,"referenceMonths",referenceMonths,
                "conditionFactor",CONDITION[condition],"seasonFactor",baseline(1,1,condition,month)/CONDITION[condition],
                "baseline",round(baseline(anchor,Math.exp(-rate*(months-referenceMonths)/12),condition,month))));
        return new Quote(snapshot,enriched);
    }

    private Map<String,Object> capAtOriginalPrice(Map<String,Object> result,Double original) {
        if(original==null) return result;
        double ceiling=BigDecimal.valueOf(original).setScale(2,RoundingMode.DOWN).doubleValue();
        if(((Number)result.get("p90")).doubleValue()<=ceiling) return result;
        var capped=new LinkedHashMap<>(result);
        for(String field:List.of("p10","p50","p90"))
            capped.put(field,Math.min(((Number)result.get(field)).doubleValue(),ceiling));
        capped.put("originalPriceCapApplied",true);
        return capped;
    }

    private boolean valid(Map<String,Object> response) {
        if(response==null) return false;
        Double low=number(response.get("p10")),mid=number(response.get("p50")),high=number(response.get("p90"));
        return low!=null&&mid!=null&&high!=null&&low>=.01&&low<=mid&&mid<=high&&high<=999_999_999_999.99
                && FEATURE_VERSION.equals(response.get("feature_version"))
                && response.get("source") instanceof String source && Set.of("model","similar","baseline").contains(source)
                && (!source.equals("model") || response.get("model_version") instanceof String)
                && response.get("reasons") instanceof List<?> && response.get("similar_items") instanceof List<?>;
    }

    private ApiException protocolError() {
        metrics.fault("upstream_protocol");
        LOG.error("event=pricing_upstream_protocol_error");
        return new ApiException(HttpStatus.BAD_GATEWAY,"定价服务响应异常，请稍后重试");
    }

    @TransactionalEventListener
    public void refreshMarketAfterTrade(TradeCompleted trade) {
        try {
            redis.opsForValue().set(marketRevisionKey(trade.categoryId()),UUID.randomUUID().toString(),Duration.ofHours(2));
        } catch (RuntimeException e) {
            LOG.warn("event=pricing_market_invalidation_failed categoryId={}",trade.categoryId(),e);
        }
    }

    private String marketRevisionKey(long category) {
        return "price:market:revision:"+category;
    }

    private Map<String,Object> market(long category,boolean demo) {
        String key=null;
        try {
            String revision=redis.opsForValue().get(marketRevisionKey(category));
            // Reads in flight when a trade commits can only refill their previous revision.
            key="price:market:v6:"+demo+":"+category+":"+Objects.toString(revision,"initial");
            String cached=redis.opsForValue().get(key);
            if(cached!=null) return json.readValue(cached,new TypeReference<>(){});
        } catch(Exception e) { LOG.warn("读取品类统计缓存失败",e); }
        var values=db.queryForList("""
                SELECT o.deal_price,i.used_months FROM t_order o JOIN t_item i ON i.id=o.item_id
                WHERE %s AND i.category_id=? AND COALESCE(o.finished_at,o.updated_at)>=NOW()-INTERVAL 90 DAY
                ORDER BY o.deal_price
                """.formatted(ELIGIBLE_TRADE),demo,category);
        Map<String,Object> stats=new LinkedHashMap<>();
        if(!values.isEmpty()) {
            var prices=values.stream().map(row->(BigDecimal)row.get("deal_price")).toList();
            var ages=values.stream().map(row->number(row.get("used_months")))
                    .filter(age->age!=null && age>=0 && age<=240).sorted().toList();
            stats.put("category_median",quantile(prices,.5));
            stats.put("cat_p25_price",quantile(prices,.25));
            stats.put("cat_p75_price",quantile(prices,.75));
            if(!ages.isEmpty()) stats.put("category_median_used_months",quantile(ages,.5));
        }
        stats.put("cat_deal_cnt_30d",db.queryForObject("""
                SELECT COUNT(*) FROM t_order o JOIN t_item i ON i.id=o.item_id WHERE i.category_id=? AND %s
                AND COALESCE(o.finished_at,o.updated_at)>=NOW()-INTERVAL 30 DAY
                """.formatted(ELIGIBLE_TRADE),Integer.class,category,demo));
        if(key!=null) {
            try { redis.opsForValue().set(key,encode(stats),Duration.ofHours(1)); }
            catch (RuntimeException e) { LOG.warn("写入品类统计缓存失败",e); }
        }
        return stats;
    }

    private double quantile(List<? extends Number> values,double probability) {
        double pos=(values.size()-1)*probability;
        int lower=(int)pos, upper=(int)Math.ceil(pos);
        return values.get(lower).doubleValue()+(pos-lower)*(values.get(upper).doubleValue()-values.get(lower).doubleValue());
    }

    private double baseline(double anchor,double usageFactor,int condition,int month) {
        int phase=switch(month) {case 2,3,9,10->1; case 1,6,12->3; case 5,7->4; default->2;};
        return Math.max(.01,anchor*usageFactor*CONDITION[condition]*SEASON[phase]);
    }

    private Map<String,Object> unavailable(double anchor,double referenceMonths,long category,int condition,int months,int month,String reason) {
        metrics.fault("service_unavailable");
        LOG.warn("event=pricing_unavailable reason={} categoryId={}",reason,category);
        double usageFactor=Math.exp(-DECAY.getOrDefault(category,.55)*(months-referenceMonths)/12);
        double mid=baseline(anchor,usageFactor,condition,month);
        var result=new LinkedHashMap<String,Object>(Map.of("p10",round(mid*.7),"p50",round(mid),"p90",round(mid*1.3),"source","baseline",
                "model_version","java-fallback","fallback_reason","定价服务暂时不可用，采用规则基线",
                "feature_version",FEATURE_VERSION,
                "serviceError","PRICING_UNAVAILABLE",
                "reasons",List.of(Map.of("name","成色折价","direction",condition==1?"neutral":"down","impact",Math.round((CONDITION[condition]/CONDITION[1]-1)*100)+"%"),
                    Map.of("name","使用时长调整","direction",months==referenceMonths?"neutral":months>referenceMonths?"down":"up",
                            "impact",Math.round((usageFactor-1)*100)+"%")),
                "similar_items",List.of()));
        result.put("pricingContext",Map.of("usedMonths",months,"usageReferenceMonths",referenceMonths,"usageAdjustment",usageFactor-1));
        return result;
    }

    public long save(long user,Long item,Quote q) {
        var r=q.result;
        var key=new GeneratedKeyHolder();
        db.update(c->{
            var statement=c.prepareStatement("INSERT INTO t_price_quote(item_id,user_id,feature_json,p10,p50,p90,source,model_version,result_json,feature_version) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS);
            statement.setObject(1,item); statement.setLong(2,user); statement.setString(3,encode(q.features));
            statement.setObject(4,r.get("p10")); statement.setObject(5,r.get("p50")); statement.setObject(6,r.get("p90"));
            statement.setString(7,r.get("source").toString()); statement.setObject(8,r.get("model_version"));
            var details=new LinkedHashMap<>(r);
            details.remove("model_audit");
            details.remove("model_features");
            statement.setString(9,encode(details)); statement.setString(10,FEATURE_VERSION);
            return statement;
        },key);
        if ("model".equals(r.get("source"))) {
            var evaluation=new LinkedHashMap<String,Object>();
            evaluation.put("summary",r.getOrDefault("metrics",Map.of()));
            evaluation.put("trainingAudit",r.getOrDefault("model_audit",Map.of()));
            db.update("INSERT IGNORE INTO t_model_version(version,sample_size,metrics) VALUES(?,?,?)",
                    r.get("model_version"),Objects.requireNonNullElse(r.get("sample_size"),0),encode(evaluation));
        }
        return key.getKey().longValue();
    }

    public Map<String,Object> owned(long id,long user) {
        var rows=db.queryForList("SELECT * FROM t_price_quote WHERE id=? AND user_id=?",id,user);
        if(rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"估价记录不存在");
        return rows.get(0);
    }

    public Map<String,Object> audit(long id) {
        var rows=db.queryForList("SELECT * FROM t_price_quote WHERE id=?",id);
        if(rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"估价记录不存在");
        return rows.get(0);
    }

    public Map<String,Object> response(Quote quote,Long quoteId,long elapsed) {
        var r=new LinkedHashMap<>(quote.result);
        r.remove("model_features");
        r.remove("model_audit");
        r.put("quoteId",quoteId); r.put("modelVersion",r.remove("model_version")); r.put("factors",r.remove("reasons"));
        r.put("featureVersion",r.remove("feature_version"));
        r.put("similarItems",r.remove("similar_items")); r.put("fallbackReason",r.remove("fallback_reason"));
        if(r.containsKey("sample_size")) r.put("sampleSize",r.remove("sample_size"));
        r.put("currency","CNY"); r.put("elapsedMs",elapsed);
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
        if(v==null||v!=Math.rint(v)||v<min||v>max) throw invalid(name+" 必须为 "+min+" 至 "+max+" 的整数");
        return v.intValue();
    }
    private Double price(Object value) {
        if (value==null) return null;
        Double v=number(value);
        if(v==null || v<.01 || v>99999999.99) throw invalid("originalPrice 必须大于零且在有效范围内");
        return v;
    }
    private Double number(Object value) {
        return value instanceof Number n && Double.isFinite(n.doubleValue()) ? n.doubleValue() : null;
    }
    private double round(double value) { return Math.max(.01,Math.round(value*100)/100.0); }
    private ApiException invalid(String message) { return new ApiException(HttpStatus.BAD_REQUEST,40003,message); }
    private String text(Map<String,Object> values,String key,int max) {
        Object value=values.get(key);
        if(value==null) return "";
        if(value instanceof String text && ("title".equals(key)?text.codePointCount(0,text.length()):text.length())<=max) return text;
        throw invalid(key+" 必须为不超过 "+max+" 个字符的文本");
    }
}
