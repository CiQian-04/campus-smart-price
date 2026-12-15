package edu.fit.trade.admin;

import edu.fit.trade.common.ApiException;
import edu.fit.trade.common.ApiResponse;
import edu.fit.trade.trade.OrderConflicts;
import edu.fit.trade.user.Sessions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;

@RestController
public class AdminDashboard {
    private static final ZoneId CAMPUS_ZONE=ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate db;
    private final Sessions sessions;
    private final OrderConflicts conflicts;

    public AdminDashboard(JdbcTemplate db,Sessions sessions,OrderConflicts conflicts) {
        this.db=db;
        this.sessions=sessions;
        this.conflicts=conflicts;
    }

    record Totals(BigDecimal amount,long deals,long registrations,long quotes) {
        static final Totals ZERO=new Totals(BigDecimal.ZERO,0,0,0);
        Totals plus(Totals other) {
            return new Totals(amount.add(other.amount),deals+other.deals,
                    registrations+other.registrations,quotes+other.quotes);
        }
    }
    record Day(LocalDate date,Totals values,LocalDate previousDate,Totals previous) {}

    @GetMapping("/api/v1/admin/dashboard")
    @Transactional(readOnly=true)
    public ApiResponse<?> dashboard(@RequestHeader(value="Authorization",required=false) String auth,
                                    @RequestParam(defaultValue="7") int days) {
        sessions.admin(auth);
        if(!Set.of(7,14,30).contains(days)) throw new ApiException("请选择近 7 天、14 天或 30 天");
        var now=ZonedDateTime.now(CAMPUS_ZONE);
        LocalDate first=now.toLocalDate().minusDays(days-1);
        long start=first.atStartOfDay(CAMPUS_ZONE).toEpochSecond();
        long previousStart=first.minusDays(days).atStartOfDay(CAMPUS_ZONE).toEpochSecond();
        long end=now.toLocalDate().plusDays(1).atStartOfDay(CAMPUS_ZONE).toEpochSecond();
        var result=db.queryForMap("""
                SELECT (SELECT COUNT(*) FROM t_item i JOIN t_user u ON u.id=i.seller_id
                        WHERE i.status=1 AND u.status=0) AS onSale,
                       (SELECT COUNT(*) FROM t_user) AS users,
                       (SELECT COUNT(*) FROM t_user WHERE auth_status=2) AS verified,
                       (SELECT COUNT(*) FROM t_report WHERE status=0) AS pendingReports,
                       (SELECT COUNT(*) FROM t_user_auth WHERE status=0) AS pendingAuth,
                       (SELECT COUNT(*) FROM t_item WHERE status=5) AS pendingItems
                """);
        result.put("days",days);
        result.put("updatedAt",now.toEpochSecond());
        result.put("anomalies",conflicts.anomalyCount());
        result.put("orderStates",db.queryForList("SELECT status,COUNT(*) AS total FROM t_order GROUP BY status"));

        // Buckets start at Beijing midnight even when the MySQL session runs in UTC.
        var buckets=db.query("""
                SELECT bucket,SUM(amount),SUM(deals),SUM(registrations),SUM(quotes) FROM (
                  SELECT (UNIX_TIMESTAMP(COALESCE(finished_at,updated_at))-?) DIV 86400 bucket,
                         SUM(deal_price) amount,COUNT(*) deals,0 registrations,0 quotes
                  FROM t_order WHERE status=30 AND COALESCE(finished_at,updated_at)>=FROM_UNIXTIME(?)
                       AND COALESCE(finished_at,updated_at)<FROM_UNIXTIME(?) GROUP BY bucket
                  UNION ALL
                  SELECT (UNIX_TIMESTAMP(created_at)-?) DIV 86400 bucket,0,0,COUNT(*),0 FROM t_user
                  WHERE created_at>=FROM_UNIXTIME(?) AND created_at<FROM_UNIXTIME(?) GROUP BY bucket
                  UNION ALL
                  SELECT (UNIX_TIMESTAMP(created_at)-?) DIV 86400 bucket,0,0,0,COUNT(*) FROM t_price_quote
                  WHERE created_at>=FROM_UNIXTIME(?) AND created_at<FROM_UNIXTIME(?) GROUP BY bucket
                ) daily GROUP BY bucket
                """,rs->{
                    Map<Integer,Totals> map=new HashMap<>();
                    while(rs.next()) map.put(rs.getInt(1),new Totals(rs.getBigDecimal(2),rs.getLong(3),
                            rs.getLong(4),rs.getLong(5)));
                    return map;
                },previousStart,previousStart,end,previousStart,previousStart,end,previousStart,previousStart,end);
        var trend=new ArrayList<Day>(days);
        Totals current=Totals.ZERO, previous=Totals.ZERO;
        for(int i=0;i<days;i++) {
            var comparison=buckets.getOrDefault(i,Totals.ZERO);
            previous=previous.plus(comparison);
            var values=buckets.getOrDefault(i+days,Totals.ZERO);
            current=current.plus(values);
            trend.add(new Day(first.plusDays(i),values,first.plusDays(i-days),comparison));
        }
        result.put("dealsToday",trend.get(days-1).values().deals());
        result.put("trend",trend);
        result.put("current",current);
        result.put("previous",previous);
        result.put("simulatedDeals",db.queryForObject("""
                SELECT COUNT(*) FROM t_order o JOIN t_price_feedback f ON f.order_id=o.id
                WHERE f.feedback_state='synthetic' AND o.status=30
                  AND COALESCE(o.finished_at,o.updated_at)>=FROM_UNIXTIME(?)
                  AND COALESCE(o.finished_at,o.updated_at)<FROM_UNIXTIME(?)
                """,Long.class,start,end));
        result.put("categories",db.queryForList("""
                SELECT COALESCE(c.name,'未分类') AS name,COUNT(*) AS deals,SUM(o.deal_price) AS amount
                FROM t_order o LEFT JOIN t_item i ON i.id=o.item_id LEFT JOIN t_category c ON c.id=i.category_id
                WHERE o.status=30 AND COALESCE(o.finished_at,o.updated_at)>=FROM_UNIXTIME(?)
                                  AND COALESCE(o.finished_at,o.updated_at)<FROM_UNIXTIME(?)
                GROUP BY c.id,c.name ORDER BY amount DESC,deals DESC,c.id
                """,start,end));
        result.put("sources",db.queryForList("""
                SELECT COALESCE(source,'unknown') AS source,COUNT(*) AS total FROM t_price_quote
                WHERE created_at>=FROM_UNIXTIME(?) AND created_at<FROM_UNIXTIME(?) GROUP BY source
                """,start,end));
        return ApiResponse.ok(result);
    }
}
