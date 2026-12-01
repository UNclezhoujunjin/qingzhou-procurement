package com.qingzhou.procurement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

final class SupplierQuotes {
    final JdbcTemplate db;
    SupplierQuotes(JdbcTemplate db){this.db=db;}
    static LocalDate today(){return LocalDate.now(ZoneId.of("Asia/Shanghai"));}
    static void authorize(Account actor){actor.require("ADMIN","BUYER");}
    Map<String,Object> compare(Account actor,long productId,int quantity,int days){
        authorize(actor);
        if(quantity<1||quantity>100000||!Set.of(30,90,365).contains(days))throw new BusinessError(400,"数量或价格分析周期无效");
        var p=new Writes(db).one("SELECT id,name,sku,unit,price,enabled FROM product WHERE id=?",productId);
        LocalDate today=today(),start=today.minusDays(days-1);
        var rows=db.queryForList("""
            SELECT q.id,q.supplier_id,s.name AS supplier_name,q.unit_price,q.min_quantity,q.lead_days,q.valid_from,q.valid_until,q.note
            FROM supplier_quote q JOIN supplier s ON s.id=q.supplier_id
            WHERE q.product_id=? AND q.enabled=TRUE AND q.valid_from<=? AND q.valid_until>=? AND q.min_quantity<=?
            ORDER BY q.supplier_id,q.valid_from DESC,q.id DESC
            """,productId,today,today,quantity);
        var latest=new LinkedHashMap<Long,Map<String,Object>>();
        for(var row:rows)latest.putIfAbsent(((Number)row.get("supplier_id")).longValue(),row);
        var quotes=new ArrayList<>(latest.values());
        quotes.sort(Comparator.<Map<String,Object>,BigDecimal>comparing(x->(BigDecimal)x.get("unit_price")).thenComparingInt(x->((Number)x.get("lead_days")).intValue()).thenComparingLong(x->((Number)x.get("supplier_id")).longValue()));
        for(var q:quotes)q.put("total",((BigDecimal)q.get("unit_price")).multiply(BigDecimal.valueOf(quantity)));
        var history=db.queryForList("""
            SELECT o.number AS order_number,s.name AS supplier_name,CAST(o.created_at AS DATE) AS order_date,
              l.unit_price,l.received_quantity-l.returned_quantity AS net_quantity
            FROM order_line l JOIN purchase_order o ON o.id=l.order_id JOIN supplier s ON s.id=o.supplier_id
            WHERE l.product_id=? AND o.created_at>=? AND o.created_at<? AND l.received_quantity>l.returned_quantity
            ORDER BY o.created_at DESC,o.id DESC
            """,productId,start.atStartOfDay(),today.plusDays(1).atStartOfDay());
        BigDecimal value=BigDecimal.ZERO;long units=0;
        var monthly=new TreeMap<String,BigDecimal[]>();
        for(var h:history){
            long n=((Number)h.get("net_quantity")).longValue();
            var weighted=((BigDecimal)h.get("unit_price")).multiply(BigDecimal.valueOf(n));value=value.add(weighted);units+=n;
            String month=h.get("order_date").toString().substring(0,7);
            var bucket=monthly.computeIfAbsent(month,k->new BigDecimal[]{BigDecimal.ZERO,BigDecimal.ZERO});
            bucket[0]=bucket[0].add(weighted);bucket[1]=bucket[1].add(BigDecimal.valueOf(n));
        }
        var trend=new ArrayList<Map<String,Object>>();
        for(var entry:monthly.entrySet())trend.add(Map.of("month",entry.getKey(),"netQuantity",entry.getValue()[1],"averagePrice",entry.getValue()[0].divide(entry.getValue()[1],2,RoundingMode.HALF_UP)));
        var result=new LinkedHashMap<String,Object>();
        result.put("tool","quotes");result.put("title","供应商报价与历史采购价格");result.put("product",p);result.put("quantity",quantity);result.put("days",days);result.put("quotes",quotes);result.put("history",history.stream().limit(20).toList());result.put("historyCount",history.size());result.put("trend",trend);
        result.put("historicalAverage",units==0?null:value.divide(BigDecimal.valueOf(units),2,RoundingMode.HALF_UP));
        if(trend.size()>1){
            var first=(BigDecimal)trend.get(0).get("averagePrice");var last=(BigDecimal)trend.get(trend.size()-1).get("averagePrice");
            if(first.signum()>0)result.put("trendChangePercent",last.subtract(first).multiply(BigDecimal.valueOf(100)).divide(first,2,RoundingMode.HALF_UP));
        }
        result.put("summary",quotes.isEmpty()?"当前数量没有符合有效期及起订量条件的报价。":"符合条件的最低报价来自 "+quotes.get(0).get("supplier_name")+"，单价 ¥"+quotes.get(0).get("unit_price")+"；请核对交期、质量、运费和实际供货情况。");
        result.put("source","供应商报价台账、已净收货的历史订单明细；历史按下单日期归集，非付款记录");
        return result;
    }
    List<Map<String,Object>> register(Account actor,long productId){
        authorize(actor);return db.queryForList("SELECT q.*,s.name AS supplier_name FROM supplier_quote q JOIN supplier s ON s.id=q.supplier_id WHERE q.product_id=? ORDER BY q.id DESC LIMIT 100",productId);
    }
}

@RestController @RequestMapping("/api/quotes")
class SupplierQuoteController {
    private final Accounts accounts;private final Writes writes;
    SupplierQuoteController(Accounts accounts,Writes writes){this.accounts=accounts;this.writes=writes;}
    @GetMapping("/compare") Map<String,Object> compare(Authentication auth,@RequestParam long productId,@RequestParam(defaultValue="1") int quantity,@RequestParam(defaultValue="90") int days){
        return new SupplierQuotes(writes.db).compare(accounts.current(auth),productId,quantity,days);
    }
    @GetMapping List<Map<String,Object>> list(Authentication auth,@RequestParam long productId){return new SupplierQuotes(writes.db).register(accounts.current(auth),productId);}
    record Input(@Positive long productId,@Positive long supplierId,@NotNull @DecimalMin("0.01") @DecimalMax("100000000") @Digits(integer=9,fraction=2) BigDecimal unitPrice,
        @Min(1) @Max(100000) int minQuantity,@Min(0) @Max(365) int leadDays,@NotNull LocalDate validFrom,@NotNull LocalDate validUntil,@Size(max=300) String note){}
    @PostMapping @Transactional Map<String,String> create(Authentication auth,@Valid @RequestBody Input in,@RequestHeader("Idempotency-Key") String key){
        var a=accounts.current(auth);SupplierQuotes.authorize(a);
        if(in.validUntil().isBefore(in.validFrom()))throw new BusinessError(400,"报价有效期结束日期不能早于开始日期");
        if(writes.claim(a,"CREATE_QUOTE",key,in.toString(),String.valueOf(in.productId()))!=null)return Map.of("message","报价已登记");
        var p=writes.one("SELECT enabled FROM product WHERE id=? FOR UPDATE",in.productId());
        if(!Boolean.TRUE.equals(p.get("enabled")))throw new BusinessError(409,"停用商品不能新增报价");
        writes.one("SELECT id FROM supplier WHERE id=?",in.supplierId());
        writes.db.update("INSERT INTO supplier_quote(product_id,supplier_id,unit_price,min_quantity,lead_days,valid_from,valid_until,note,created_by) VALUES (?,?,?,?,?,?,?,?,?)",
            in.productId(),in.supplierId(),in.unitPrice(),in.minQuantity(),in.leadDays(),in.validFrom(),in.validUntil(),Objects.toString(in.note(),""),a.id());
        writes.audit(a,"新增供应商报价",String.valueOf(in.productId()),"供应商 "+in.supplierId()+"；单价 "+in.unitPrice());
        return Map.of("message","报价已登记");
    }
    record State(@NotNull @Min(0) Integer version){}
    @PutMapping("/{id}/withdraw") @Transactional Map<String,String> withdraw(Authentication auth,@PathVariable long id,@Valid @RequestBody State state){
        var a=accounts.current(auth);SupplierQuotes.authorize(a);
        if(writes.db.update("UPDATE supplier_quote SET enabled=FALSE,version=version+1 WHERE id=? AND enabled=TRUE AND version=?",id,state.version())!=1)throw new BusinessError(409,"报价已经失效或版本变化，请刷新");
        writes.audit(a,"撤销供应商报价",String.valueOf(id),"保留历史报价记录");
        return Map.of("message","报价已撤销");
    }
}
