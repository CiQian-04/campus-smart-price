package edu.fit.trade.common;

import org.springframework.stereotype.Component;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

@Component
public class OpsMetrics {
    private static final long[] BUCKETS={50,100,200,350,600,1000,2000,5000};
    private final LongAdder[] latency=new LongAdder[BUCKETS.length+1];
    private final LongAdder http=new LongAdder(), clientErrors=new LongAdder(), serverErrors=new LongAdder();
    private final LongAdder pricingMillis=new LongAdder(), orderConflicts=new LongAdder();
    private final Map<String,LongAdder> quotes=new ConcurrentHashMap<>(), pricingFaults=new ConcurrentHashMap<>();

    public OpsMetrics() {
        for(int i=0;i<latency.length;i++) latency[i]=new LongAdder();
    }

    public void http(int status) {
        http.increment();
        if(status>=500) serverErrors.increment();
        else if(status>=400) clientErrors.increment();
    }

    public void quote(String source,long millis) {
        quotes.computeIfAbsent(source,key->new LongAdder()).increment();
        pricingMillis.add(millis);
        int index=0;
        while(index<BUCKETS.length && millis>BUCKETS[index]) index++;
        latency[index].increment();
    }

    public void fault(String reason) { pricingFaults.computeIfAbsent(reason,key->new LongAdder()).increment(); }
    public void orderConflict() { orderConflicts.increment(); }

    public Map<String,Object> snapshot() {
        var counts=counts(quotes);
        long total=counts.values().stream().mapToLong(Long::longValue).sum();
        long errors=serverErrors.sum(), requests=http.sum();
        var result=new LinkedHashMap<String,Object>();
        result.put("httpRequests",requests);
        result.put("httpClientErrors",clientErrors.sum());
        result.put("httpServerErrors",errors);
        result.put("httpServerErrorRate",(double)errors/Math.max(1,requests));
        result.put("pricingSources",counts);
        result.put("pricingFaults",counts(pricingFaults));
        result.put("pricingModelRate",(double)counts.getOrDefault("model",0L)/Math.max(1,total));
        result.put("pricingFallbackRate",(double)(total-counts.getOrDefault("model",0L))/Math.max(1,total));
        result.put("pricingAvgMs",(double)pricingMillis.sum()/Math.max(1,total));
        Map<String,Long> buckets=new LinkedHashMap<>();
        for(int i=0;i<BUCKETS.length;i++) buckets.put(String.valueOf(BUCKETS[i]),latency[i].sum());
        buckets.put("over5000",latency[BUCKETS.length].sum());
        result.put("pricingLatencyMsBuckets",buckets);
        result.put("orderConflicts",orderConflicts.sum());
        return result;
    }

    private Map<String,Long> counts(Map<String,LongAdder> source) {
        var totals=new java.util.TreeMap<String,Long>();
        source.forEach((key,value)->totals.put(key,value.sum()));
        return totals;
    }
}
