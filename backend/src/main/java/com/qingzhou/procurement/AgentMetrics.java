package com.qingzhou.procurement;

import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Component;

/** Bounded recent-request telemetry. No questions, identities or model output are retained. */
@Component
class AgentMetrics {
    private static final int LIMIT=500;
    private final Deque<Sample> samples=new ArrayDeque<>();
    private final Instant startedAt=Instant.now();
    record Sample(String mode,String modelStatus,String resultStatus,long elapsedMs,long modelMs){}

    synchronized void record(String mode,String modelStatus,String resultStatus,long elapsedMs,long modelMs){
        if(samples.size()==LIMIT)samples.removeFirst();
        samples.addLast(new Sample(mode,modelStatus,resultStatus,elapsedMs,modelMs));
    }

    synchronized Map<String,Object> summary(){
        var all=List.copyOf(samples);
        var model=all.stream().filter(s->s.mode().equals("model")).toList();
        var durations=all.stream().map(Sample::elapsedMs).sorted().toList();
        long successes=model.stream().filter(s->s.modelStatus().equals("ready")).count();
        long fallback=model.stream().filter(s->s.resultStatus().equals("fallback")).count();
        var statuses=new TreeMap<String,Long>();
        for(var s:model)statuses.merge(s.modelStatus(),1L,Long::sum);
        var result=new LinkedHashMap<String,Object>();
        result.put("startedAt",startedAt.toString());
        result.put("windowLimit",LIMIT);
        result.put("requests",all.size());
        result.put("modelRequests",model.size());
        result.put("directRequests",all.size()-model.size());
        result.put("modelSuccesses",successes);
        result.put("fallbackQueries",fallback);
        result.put("avgMs",durations.stream().mapToLong(Long::longValue).average().orElse(0));
        result.put("p95Ms",durations.isEmpty()?0:durations.get((int)Math.ceil(durations.size()*.95)-1));
        result.put("modelAvgMs",model.stream().mapToLong(Sample::modelMs).average().orElse(0));
        result.put("modelStatuses",statuses);
        result.put("executionErrors",all.stream().filter(s->s.resultStatus().equals("execution_error")).count());
        return result;
    }
}
