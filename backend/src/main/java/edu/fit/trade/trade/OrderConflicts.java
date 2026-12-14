package edu.fit.trade.trade;

import edu.fit.trade.common.OpsMetrics;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Map;

@Service
public class OrderConflicts {
    record Attempt(Long orderId, long itemId, String action, Integer orderStatus, int requestedStatus, Integer itemStatus) {}
    record Event(Attempt attempt, String reason, String detail) {}

    private static final org.slf4j.Logger LOG=LoggerFactory.getLogger(OrderConflicts.class);
    private static final String ANOMALIES_SQL="""
            SELECT i.id item_id,i.title,i.status item_status,o.id order_id,o.order_no,o.status order_status
            FROM t_item i LEFT JOIN t_order o ON o.active_item_id=i.id
            WHERE (i.status=2 AND o.id IS NULL) OR (i.status<>2 AND o.id IS NOT NULL)
            UNION ALL
            SELECT o.item_id,NULL,NULL,o.id,o.order_no,o.status
            FROM t_order o LEFT JOIN t_item i ON i.id=o.active_item_id
            WHERE o.active_item_id IS NOT NULL AND i.id IS NULL
            """;
    private final JdbcTemplate db;
    private final OpsMetrics metrics;
    private final TransactionTemplate writes;

    public OrderConflicts(JdbcTemplate db,OpsMetrics metrics,PlatformTransactionManager manager) {
        this.db=db;
        this.metrics=metrics;
        this.writes=new TransactionTemplate(manager);
        writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase=TransactionPhase.AFTER_ROLLBACK)
    public void record(Event event) {
        metrics.orderConflict();
        var attempt=event.attempt();
        try {
            writes.executeWithoutResult(tx->db.update("""
                    INSERT INTO t_order_conflict
                      (order_id,item_id,action,reason,order_status,requested_status,item_status,detail,trace_id)
                    VALUES(?,?,?,?,?,?,?,?,?)
                    """,attempt.orderId(),attempt.itemId(),attempt.action(),event.reason(),attempt.orderStatus(),
                    attempt.requestedStatus(),attempt.itemStatus(),event.detail(),MDC.get("traceId")));
        } catch(RuntimeException error) {
            LOG.error("event=order_conflict_record_failed orderId={} itemId={} reason={}",
                    attempt.orderId(),attempt.itemId(),event.reason(),error);
        }
    }

    @Transactional(readOnly=true)
    public Map<String,Object> board(int days) {
        long cutoff=Instant.now().minusSeconds(days*86_400L).getEpochSecond();
        var reasons=db.queryForList("""
                SELECT reason,COUNT(*) AS total FROM t_order_conflict
                WHERE occurred_at>=FROM_UNIXTIME(?) GROUP BY reason ORDER BY total DESC,reason
                """,cutoff);
        long total=reasons.stream().mapToLong(row->((Number)row.get("total")).longValue()).sum();
        var recent=db.queryForList("""
                SELECT c.id,c.order_id,o.order_no,c.item_id,i.title,c.action,c.reason,c.order_status,
                       c.requested_status,c.item_status,c.detail,c.trace_id,UNIX_TIMESTAMP(c.occurred_at) occurred_epoch
                FROM t_order_conflict c
                LEFT JOIN t_order o ON o.id=c.order_id LEFT JOIN t_item i ON i.id=c.item_id
                WHERE c.occurred_at>=FROM_UNIXTIME(?)
                ORDER BY c.occurred_at DESC,c.id DESC LIMIT 50
                """,cutoff);
        var anomalies=db.queryForList(ANOMALIES_SQL+" ORDER BY item_id,order_id LIMIT 50");
        return Map.of("total",total,"reasons",reasons,"recent",recent,
                "anomalyCount",anomalyCount(),"anomalies",anomalies);
    }

    public long anomalyCount() {
        return db.queryForObject("SELECT COUNT(*) FROM ("+ANOMALIES_SQL+") inconsistent",Long.class);
    }

    @Scheduled(fixedDelayString="${orders.audit-ms:60000}")
    public void checkOrderStates() {
        long anomalies=anomalyCount();
        if(anomalies>0) LOG.error("event=order_state_inconsistent count={}",anomalies);
    }
}
