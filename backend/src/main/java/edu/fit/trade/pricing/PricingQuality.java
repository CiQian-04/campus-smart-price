package edu.fit.trade.pricing;

import edu.fit.trade.common.ApiResponse;
import edu.fit.trade.common.OpsMetrics;
import edu.fit.trade.trade.OrderConflicts;
import edu.fit.trade.user.Sessions;
import java.util.LinkedHashMap;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class PricingQuality {
    private final JdbcTemplate db;
    private final Sessions sessions;
    private final PricingService pricing;
    private final OpsMetrics metrics;
    private final OrderConflicts orderConflicts;

    public PricingQuality(JdbcTemplate db,Sessions sessions,PricingService pricing,OpsMetrics metrics,OrderConflicts orderConflicts) {
        this.db=db; this.sessions=sessions; this.pricing=pricing; this.metrics=metrics; this.orderConflicts=orderConflicts;
    }

    @Scheduled(fixedDelayString="${pricing.quality-refresh-ms:3600000}")
    @Transactional
    public void summarize() {
        db.update("DELETE FROM t_price_quality_daily WHERE report_day=CURRENT_DATE");
        db.update("""
                INSERT INTO t_price_quality_daily
                  (report_day,category_id,quote_source,model_version,total_count,valid_count,missing_count,anomaly_count,
                   mae,mape,picp,avg_width,avg_relative_width)
                SELECT CURRENT_DATE,f.category_id,COALESCE(f.quote_source,'none'),COALESCE(f.model_version,'none'),
                       COUNT(*),SUM(f.feedback_state='valid'),SUM(f.feedback_state='missing_quote'),SUM(f.feedback_state='anomalous'),
                       AVG(IF(f.feedback_state='valid',ABS(f.quote_price-f.deal_price),NULL)),
                       AVG(IF(f.feedback_state='valid' AND f.deal_price>=5,ABS(f.quote_price-f.deal_price)/NULLIF(f.deal_price,0),NULL)),
                       AVG(IF(f.feedback_state='valid',f.in_interval,NULL)),
                       AVG(IF(f.feedback_state='valid',q.p90-q.p10,NULL)),
                       AVG(IF(f.feedback_state='valid',(q.p90-q.p10)/NULLIF(f.deal_price,0),NULL))
                FROM t_price_feedback f JOIN t_order o ON o.id=f.order_id
                LEFT JOIN t_price_quote q ON q.id=f.quote_id
                WHERE f.feedback_state<>'synthetic' AND COALESCE(o.finished_at,o.updated_at)>=NOW()-INTERVAL 30 DAY
                GROUP BY f.category_id,COALESCE(f.quote_source,'none'),COALESCE(f.model_version,'none')
                ON DUPLICATE KEY UPDATE total_count=VALUES(total_count),valid_count=VALUES(valid_count),
                       missing_count=VALUES(missing_count),anomaly_count=VALUES(anomaly_count),mae=VALUES(mae),
                       mape=VALUES(mape),picp=VALUES(picp),avg_width=VALUES(avg_width),avg_relative_width=VALUES(avg_relative_width)
                """);
        Long missing=db.queryForObject("""
                SELECT COUNT(*) FROM t_order o LEFT JOIN t_price_feedback f ON f.order_id=o.id
                WHERE o.status=30 AND f.id IS NULL
                """,Long.class);
        if(missing!=null&&missing>0) LoggerFactory.getLogger(getClass()).warn("event=completed_without_feedback count={}",missing);
    }

    @GetMapping("/evaluation")
    public ApiResponse<?> evaluation(@RequestHeader(value="Authorization",required=false) String auth) {
        sessions.admin(auth);
        var result=new LinkedHashMap<String,Object>();
        result.put("model",pricing.evaluation());
        result.put("categories",db.queryForList("SELECT id,name FROM t_category"));
        result.put("warnings",db.queryForList("""
                WITH recent AS (
                    SELECT f.category_id,COALESCE(o.finished_at,o.updated_at) ts,
                        f.in_interval hit,(f.deal_price-f.quote_price)/f.quote_price bias
                    FROM t_price_feedback f JOIN t_order o ON o.id=f.order_id
                    WHERE o.status=30 AND f.feedback_state='valid' AND f.quote_price>0
                        AND COALESCE(o.finished_at,o.updated_at)>=NOW()-INTERVAL 30 DAY
                )
                SELECT 'coverage' kind,NULL category,AVG(hit) metric,COUNT(*) samples
                FROM recent WHERE ts>=NOW()-INTERVAL 7 DAY HAVING AVG(hit)<0.7
                UNION ALL
                SELECT 'bias',NULL,AVG(IF(ts>=NOW()-INTERVAL 7 DAY,bias,NULL)),COUNT(*)
                FROM recent WHERE ts>=NOW()-INTERVAL 14 DAY
                HAVING ABS(AVG(IF(ts>=NOW()-INTERVAL 7 DAY,bias,NULL)))>0.10
                    AND ABS(AVG(IF(ts<NOW()-INTERVAL 7 DAY,bias,NULL)))>0.10
                UNION ALL
                SELECT 'category',category_id,AVG(bias),COUNT(*) FROM recent
                GROUP BY category_id HAVING ABS(AVG(bias))>0.25
                """));
        result.put("deals",db.queryForList("""
                SELECT f.category_id category,f.quote_price predicted,f.deal_price actual,
                       f.quote_source source,f.model_version version,f.feedback_state state,
                       f.in_interval covered
                FROM t_price_feedback f JOIN t_order o ON o.id=f.order_id
                WHERE o.status=30 AND f.feedback_state IN ('valid','synthetic')
                  AND f.quote_price>0 AND f.deal_price>0
                  AND COALESCE(o.finished_at,o.updated_at)>=NOW()-INTERVAL 30 DAY
                ORDER BY COALESCE(o.finished_at,o.updated_at) DESC,o.id DESC LIMIT 1000
                """));
        return ApiResponse.ok(result);
    }

    @GetMapping("/reports/export/{type}")
    public ApiResponse<?> export(@RequestHeader(value="Authorization",required=false) String auth,
                                 @PathVariable String type) {
        sessions.admin(auth);
        String sql=switch (type) {
            case "orders" -> """
                SELECT o.id,o.item_id,o.buyer_id,o.seller_id,o.status,o.deal_price,o.created_at,o.finished_at,
                       f.quote_price,f.quote_source,f.model_version,f.feedback_state
                FROM t_order o LEFT JOIN t_price_feedback f ON f.order_id=o.id ORDER BY o.id DESC
                """;
            case "users" -> """
                SELECT id,role,auth_status,status,credit_score,deal_count,created_at FROM t_user ORDER BY id
                """;
            case "quality" -> """
                SELECT s.report_day,c.name category,s.category_id,s.quote_source,s.model_version,
                       s.valid_count,s.missing_count,s.anomaly_count,s.mae,s.mape,s.picp,s.avg_width
                FROM t_price_quality_daily s LEFT JOIN t_category c ON c.id=s.category_id
                WHERE report_day=(SELECT MAX(report_day) FROM t_price_quality_daily) ORDER BY category_id
                """;
            default -> throw new edu.fit.trade.common.ApiException("未知报表类型");
        };
        return ApiResponse.ok(db.queryForList(sql));
    }

    @GetMapping("/pricing-quality")
    public ApiResponse<?> quality(@RequestHeader(value="Authorization",required=false) String auth) {
        sessions.admin(auth);
        return ApiResponse.ok(db.queryForList("""
                SELECT s.*,c.name category_name,CASE
                  WHEN s.valid_count<30 THEN 'collect_samples'
                  WHEN s.quote_source<>'model' THEN 'evaluate_candidate'
                  WHEN s.mape>.15 OR s.picp<.8 OR s.avg_relative_width>.90 THEN 'review_retraining'
                  ELSE 'monitor' END recommendation
                FROM t_price_quality_daily s LEFT JOIN t_category c ON c.id=s.category_id
                WHERE s.report_day=(SELECT MAX(report_day) FROM t_price_quality_daily)
                ORDER BY s.category_id,s.quote_source,s.model_version
                """));
    }

    @GetMapping("/pricing-quotes/{id}")
    public ApiResponse<?> quote(@RequestHeader(value="Authorization",required=false) String auth,@PathVariable long id) {
        sessions.admin(auth);
        return ApiResponse.ok(pricing.audit(id));
    }

    @GetMapping("/ops")
    public ApiResponse<?> operations(@RequestHeader(value="Authorization",required=false) String auth) {
        sessions.admin(auth);
        var output=metrics.snapshot();
        output.put("orderStateAnomalies",orderConflicts.anomalyCount());
        return ApiResponse.ok(output);
    }
}
