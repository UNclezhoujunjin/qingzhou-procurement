package com.qingzhou.procurement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class BusinessInsights {
    private final Writes writes;
    BusinessInsights(Writes writes){this.writes=writes;}

    record Demand(long issued,long returned,long events) {
        long estimate(int days){return BigDecimal.valueOf(Math.max(0,issued-returned)).multiply(BigDecimal.valueOf(days))
            .divide(BigDecimal.valueOf(30),0,RoundingMode.CEILING).longValueExact();}
    }
    static final Demand NO_HISTORY=new Demand(0,0,0);
    boolean canForecast(Account actor){return actor.is("ADMIN","WAREHOUSE","BUYER");}
    Map<Long,Demand> demand(Account actor){
        if(!canForecast(actor))return Map.of();
        var result=new HashMap<Long,Demand>();
        var to=LocalDate.now().atStartOfDay().plusDays(1);
        for(var row:writes.db.queryForList("""
            SELECT product_id,
              SUM(CASE WHEN business_type='ISSUE' THEN -quantity ELSE 0 END) AS issued,
              SUM(CASE WHEN business_type='ISSUE_RETURN' THEN quantity ELSE 0 END) AS returned,
              COUNT(*) AS events
            FROM stock_movement
            WHERE business_type IN ('ISSUE','ISSUE_RETURN') AND created_at>=? AND created_at<?
            GROUP BY product_id
            """,to.minusDays(30),to)){
            result.put(num(row,"product_id"),new Demand(num(row,"issued"),num(row,"returned"),num(row,"events")));
        }
        return result;
    }
    Map<String,Object> forecast(Account actor){
        if(!canForecast(actor))return Map.of("tool","forecast","title","需求预测","message","需求预测仅向管理员、采购及仓储角色开放。");
        var history=demand(actor);
        var rows=new ArrayList<Map<String,Object>>();
        for(var product:writes.db.queryForList("SELECT id,name,sku,unit,stock FROM product WHERE enabled=TRUE ORDER BY id")){
            var d=history.getOrDefault(num(product,"id"),NO_HISTORY);
            if(d.events()==0)continue;
            rows.add(Map.of("商品",product.get("name"),"SKU",product.get("sku"),"单位",product.get("unit"),
                "当前库存",product.get("stock"),"近30天领用",d.issued(),"近30天归还",d.returned(),"未来7天",d.estimate(7),"未来30天",d.estimate(30)));
        }
        rows.sort(Comparator.<Map<String,Object>>comparingLong(r->num(r,"未来7天")).reversed());
        return Map.of("tool","forecast","title","物资需求预测","summary","最近30个日历日净领用量 / 30 × 预测天数，向上取整。仅使用领用与归还，不把收货、盘点或退货视为需求。无历史商品不参与预测；数据稀少时仅供参考。",
            "rows",rows,"columns",List.of("商品","SKU","单位","当前库存","近30天领用","近30天归还","未来7天","未来30天"),
            "message",rows.isEmpty()?"近期暂无领用或归还记录，无法给出需求预测。":"");
    }

    Map<String,Object> report(Account actor){
        var to=LocalDate.now().plusDays(1).atStartOfDay();
        var args=new ArrayList<Object>(List.of(to.minusDays(7),to));
        String scope=scope(actor,args);
        var counts=writes.db.queryForList("""
            SELECT r.status,COUNT(*) AS total FROM purchase_request r JOIN app_user u ON u.id=r.applicant_id
            WHERE r.created_at>=? AND r.created_at<? AND r.lifecycle_state='ACTIVE'
            """+scope+" GROUP BY r.status ORDER BY r.status",args.toArray());
        var amount=writes.db.queryForObject("""
            SELECT COALESCE(SUM(l.quantity*l.unit_price),0) FROM purchase_request r JOIN app_user u ON u.id=r.applicant_id
            JOIN request_line l ON l.request_id=r.id WHERE r.created_at>=? AND r.created_at<?
            AND r.lifecycle_state='ACTIVE' AND r.status<>'REJECTED'
            """+scope,BigDecimal.class,args.toArray());
        var labels=Map.of("PENDING","待审批","APPROVED","待下单","REJECTED","已驳回","ORDERED","已下单","RECEIVED","已入库");
        var rows=counts.stream().map(r->Map.<String,Object>of("状态",labels.getOrDefault(r.get("status").toString(),r.get("status").toString()),"申请数",r.get("total"))).toList();
        long total=counts.stream().mapToLong(r->num(r,"total")).sum();
        long low=writes.db.queryForObject("SELECT COUNT(*) FROM product WHERE enabled=TRUE AND stock<min_stock",Long.class);
        Long priceWarnings=writes.db.queryForObject("""
            SELECT COUNT(*) FROM purchase_request r JOIN app_user u ON u.id=r.applicant_id
            JOIN request_line l ON l.request_id=r.id JOIN product p ON p.id=l.product_id
            WHERE r.created_at>=? AND r.created_at<? AND r.lifecycle_state='ACTIVE' AND r.status='PENDING'
            AND ABS(l.unit_price-p.price)>=p.price*0.20
            """+scope,Long.class,args.toArray());
        Long budgetWarnings=writes.db.queryForObject("""
            SELECT COUNT(*) FROM (
              SELECT r.id FROM purchase_request r JOIN app_user u ON u.id=r.applicant_id
              JOIN request_line l ON l.request_id=r.id
              WHERE r.created_at>=? AND r.created_at<? AND r.lifecycle_state='ACTIVE'
              AND r.status='PENDING' AND r.budget IS NOT NULL
            """+scope+" GROUP BY r.id,r.budget HAVING SUM(l.quantity*l.unit_price)>r.budget) flagged",Long.class,args.toArray());
        return Map.of("tool","report","title","近7天采购经营报告","summary","统计期间 "+to.minusDays(7).toLocalDate()+" 至 "+to.minusDays(1).toLocalDate()+"；当前账号可见申请 "+total+" 笔，非驳回申请参考金额 ¥"+amount+"；当前低库存商品 "+low+" 项；本期待审批明细中有 "+priceWarnings+" 项申请单价与当前参考价相差至少20%，"+budgetWarnings+" 笔申请超过登记预算。建议优先处理待审批、待下单、价格核对及库存预警。",
            "columns",List.of("状态","申请数"),"rows",rows,"message",rows.isEmpty()?"本期没有可见采购申请。":"");
    }

    Map<String,Object> approval(Account actor,String id){
        actor.require("ADMIN","MANAGER");
        var req=writes.one(ProcurementService.REQUEST_SELECT+" WHERE r.id=?",id);
        if(actor.is("MANAGER")&&!actor.department().equals(req.get("department"))&&(req.get("approver_id")==null||num(req,"approver_id")!=actor.id()))throw new BusinessError(403,"只能分析本部门或明确指派给自己的申请");
        if(req.get("approver_id")!=null&&num(req,"approver_id")!=actor.id())throw new BusinessError(403,"只能分析自己负责的审批");
        if(num(req,"applicant_id")==actor.id())throw new BusinessError(403,"不能审批自己的申请");
        var lines=writes.db.queryForList("""
            SELECT l.product_id,l.product_name,l.quantity,l.unit_price,p.price,p.enabled
            FROM request_line l JOIN product p ON p.id=l.product_id WHERE l.request_id=? ORDER BY l.product_id
            """,id);
        var warnings=new ArrayList<String>();
        BigDecimal amount=BigDecimal.ZERO;
        for(var line:lines){
            BigDecimal price=decimal(line.get("unit_price")),current=decimal(line.get("price"));
            amount=amount.add(price.multiply(BigDecimal.valueOf(num(line,"quantity"))));
            String name=line.get("product_name").toString();
            if(!Boolean.TRUE.equals(line.get("enabled")))warnings.add(name+" 已停用。");
            if(price.subtract(current).abs().compareTo(current.multiply(new BigDecimal("0.20")))>=0)
                warnings.add(name+" 申请单价与当前参考价相差至少20%，请核价。");
            var args=new ArrayList<Object>(List.of(line.get("product_id"),id));
            String visibility=scope(actor,args);
            Long duplicates=writes.db.queryForObject("""
                SELECT COUNT(DISTINCT r.id) FROM purchase_request r JOIN app_user u ON u.id=r.applicant_id
                JOIN request_line l ON l.request_id=r.id WHERE l.product_id=? AND r.id<>?
                AND r.lifecycle_state='ACTIVE' AND (r.status IN ('PENDING','APPROVED') OR EXISTS (
                  SELECT 1 FROM purchase_order o JOIN order_line ol ON ol.order_id=o.id
                  WHERE o.request_id=r.id AND ol.product_id=l.product_id AND o.lifecycle_state='ACTIVE'
                  AND ol.quantity>ol.received_quantity-ol.returned_quantity))
                """+visibility,Long.class,args.toArray());
            if(duplicates!=null&&duplicates>0)warnings.add(name+" 还有 "+duplicates+" 笔可见待处理或在途采购，请核对是否重复需求。");
        }
        Object cap=req.get("budget");
        if(cap==null)warnings.add("该申请未登记预算上限，无法判定是否超预算。");
        else if(amount.compareTo(decimal(cap))>0)warnings.add("申请金额超过登记预算。");
        return Map.of("title","审批辅助分析","summary","申请 "+req.get("number")+"，共 "+lines.size()+" 项商品，合计 ¥"+amount+"。"+(cap==null?"未登记预算。":"预算 ¥"+cap+"。"),
            "warnings",warnings,"note","仅为规则提示，需结合用途、价格及实际需求人工判断。");
    }

    private static String scope(Account actor,List<Object> args){
        if(actor.is("EMPLOYEE")){args.add(actor.id());return " AND r.applicant_id=?";}
        if(actor.is("MANAGER")){args.add(actor.department());return " AND u.department=?";}
        return "";
    }
    private static long num(Map<String,Object> row,String key){return ((Number)row.get(key)).longValue();}
    private static BigDecimal decimal(Object value){return new BigDecimal(value.toString());}
}
