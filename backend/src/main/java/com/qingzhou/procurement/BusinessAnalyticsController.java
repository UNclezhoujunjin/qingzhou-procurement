package com.qingzhou.procurement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Read-only analytics. Period, department and warehouse are deliberately separate scopes. */
@RestController
@RequestMapping("/api/analytics")
class BusinessAnalyticsController {
    private final Accounts accounts; private final Writes writes;
    private final InventoryAssistant assistant; private final ObjectMapper json;
    BusinessAnalyticsController(Accounts accounts,Writes writes,InventoryAssistant assistant,ObjectMapper json){
        this.accounts=accounts;this.writes=writes;this.assistant=assistant;this.json=json;
    }
    record Filter(LocalDate from,LocalDate to,String department,Long warehouseId){}
    @GetMapping @Transactional(readOnly=true)
    Map<String,Object> dashboard(Authentication auth,
        @RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate to,
        @RequestParam(defaultValue="") String department,@RequestParam(required=false) Long warehouseId){
        return collect(accounts.current(auth),new Filter(from,to,department,warehouseId));
    }
    private Map<String,Object> collect(Account actor,Filter f){
        actor.require("ADMIN","MANAGER","BUYER","WAREHOUSE");
        boolean purchases=actor.is("ADMIN","MANAGER","BUYER"),stock=actor.is("ADMIN","BUYER","WAREHOUSE");
        boolean budget=actor.is("ADMIN","MANAGER"),suppliers=actor.is("ADMIN","BUYER");
        LocalDate today=SupplierQuotes.today(),to=f.to()==null?today:f.to(),from=f.from()==null?to.minusDays(89):f.from();
        if(from.isAfter(to)||to.isAfter(today)||from.isBefore(to.minusDays(365)))throw new BusinessError(400,"请选择不超过366天且不晚于今天的日期范围");
        String department=Objects.toString(f.department(),"").strip();
        if(department.length()>64)throw new BusinessError(400,"部门筛选无效");
        if(actor.is("MANAGER")){
            if(!department.isBlank()&&!department.equals(actor.department()))throw new BusinessError(403,"只能查看本部门经营数据");
            department=actor.department();
        }
        if(!purchases&&!department.isBlank())throw new BusinessError(403,"当前角色不能查看部门采购数据");
        if(!stock&&f.warehouseId()!=null)throw new BusinessError(403,"当前角色不能查看分仓经营数据");
        var db=writes.db;var result=new LinkedHashMap<String,Object>();
        result.put("from",from.toString());result.put("to",to.toString());result.put("department",department);
        result.put("departments",purchases?(actor.is("MANAGER")?List.of(actor.department()):db.queryForList("SELECT DISTINCT department FROM app_user WHERE deleted=FALSE ORDER BY department",String.class)):List.of());
        var args=new ArrayList<Object>(List.of(from.atStartOfDay(),to.plusDays(1).atStartOfDay()));
        String dept=department.isBlank()?"":" AND COALESCE(r.budget_department,u.department)=?";
        if(!department.isBlank())args.add(department);
        String requestBase=" FROM purchase_request r JOIN app_user u ON u.id=r.applicant_id WHERE r.created_at>=? AND r.created_at<? AND r.lifecycle_state='ACTIVE'"+dept;
        String linesBase=" FROM purchase_request r JOIN app_user u ON u.id=r.applicant_id JOIN request_line l ON l.request_id=r.id JOIN product p ON p.id=l.product_id WHERE r.created_at>=? AND r.created_at<? AND r.lifecycle_state='ACTIVE' AND r.status<>'REJECTED'"+dept;
        var recommendations=new ArrayList<Map<String,Object>>();
        if(purchases){
            var metrics=db.queryForMap("SELECT COUNT(DISTINCT r.id) AS requests,COALESCE(SUM(l.quantity*l.unit_price),0) AS amount,COUNT(*) AS lines"+linesBase,args.toArray());
            var statuses=db.queryForList("SELECT r.status,COUNT(*) AS total"+requestBase+" GROUP BY r.status ORDER BY r.status",args.toArray());
            var trend=db.queryForList("SELECT EXTRACT(YEAR FROM r.created_at) AS period_year,EXTRACT(MONTH FROM r.created_at) AS period_month,COALESCE(SUM(l.quantity*l.unit_price),0) AS amount,COUNT(DISTINCT r.id) AS requests"+linesBase+" GROUP BY EXTRACT(YEAR FROM r.created_at),EXTRACT(MONTH FROM r.created_at) ORDER BY period_year,period_month",args.toArray());
            var categories=db.queryForList("SELECT p.category, SUM(l.quantity*l.unit_price) AS amount"+linesBase+" GROUP BY p.category ORDER BY amount DESC,p.category",args.toArray());
            var approval=db.queryForList("SELECT r.created_at,MAX(s.decided_at) AS decided_at FROM purchase_request r JOIN app_user u ON u.id=r.applicant_id JOIN request_approval_step s ON s.request_id=r.id AND s.round_no=r.approval_round WHERE r.created_at>=? AND r.created_at<? AND r.lifecycle_state='ACTIVE' AND r.status IN ('APPROVED','REJECTED','ORDERED','RECEIVED') AND s.decided_at IS NOT NULL"+dept+" GROUP BY r.id,r.created_at",args.toArray());
            double avgHours=approval.stream().mapToDouble(r->Duration.between(timestamp(r.get("created_at")),timestamp(r.get("decided_at"))).toMinutes()/60.0).average().orElse(0);
            result.put("purchase",Map.of("metrics",metrics,"statuses",statuses,"trend",trend,"categories",categories,"approvalSample",approval.size(),"approvalHours",Math.max(0,avgHours)));
            long pending=statuses.stream().filter(r->"PENDING".equals(r.get("status"))).mapToLong(r->num(r,"total")).sum();
            if(pending>0)recommendations.add(Map.of("id","approval","text","本期有 "+pending+" 笔待审批申请，建议优先检查审批待办。"));
        }
        if(suppliers){
            String base=" FROM purchase_order o JOIN purchase_request r ON r.id=o.request_id JOIN app_user u ON u.id=r.applicant_id JOIN supplier s ON s.id=o.supplier_id JOIN order_line l ON l.order_id=o.id WHERE o.created_at>=? AND o.created_at<? AND o.lifecycle_state='ACTIVE'"+dept;
            var ranking=db.queryForList("SELECT s.name,s.lead_time_days,COUNT(DISTINCT o.id) AS orders,COUNT(DISTINCT CASE WHEN o.fulfillment_status='RECEIVED' THEN o.id ELSE NULL END) AS received,SUM(l.quantity*l.unit_price) AS amount,SUM((l.received_quantity-l.returned_quantity)*l.unit_price) AS net_received_value"+base+" GROUP BY s.id,s.name,s.lead_time_days ORDER BY amount DESC,s.name LIMIT 20",args.toArray());
            var price=db.queryForList("SELECT l.sku,l.product_name,EXTRACT(YEAR FROM o.created_at) AS period_year,EXTRACT(MONTH FROM o.created_at) AS period_month,SUM((l.received_quantity-l.returned_quantity)*l.unit_price)/NULLIF(SUM(l.received_quantity-l.returned_quantity),0) AS average_price,SUM(l.received_quantity-l.returned_quantity) AS net_quantity"+base+" AND l.received_quantity>l.returned_quantity GROUP BY l.sku,l.product_name,EXTRACT(YEAR FROM o.created_at),EXTRACT(MONTH FROM o.created_at) ORDER BY period_year DESC,period_month DESC,l.sku LIMIT 100",args.toArray());
            result.put("suppliers",Map.of("ranking",ranking,"priceTrend",price));
        }
        if(stock){
            var warehouses=db.queryForList("SELECT id,name FROM warehouse ORDER BY id");
            if(f.warehouseId()!=null&&warehouses.stream().noneMatch(r->num(r,"id")==f.warehouseId()))throw new BusinessError(400,"仓库不存在");
            result.put("warehouses",warehouses);result.put("warehouseId",f.warehouseId()==null?0:f.warehouseId());
            String stockBase=" FROM product p WHERE p.enabled=TRUE";
            String quantity=f.warehouseId()==null?"p.stock":"COALESCE((SELECT ws.quantity FROM warehouse_stock ws WHERE ws.product_id=p.id AND ws.warehouse_id=?),CASE WHEN ?=1 AND NOT EXISTS(SELECT 1 FROM warehouse_stock z WHERE z.product_id=p.id) THEN p.stock ELSE 0 END)";
            Object[] stockArgs=f.warehouseId()==null?new Object[]{}:new Object[]{f.warehouseId(),f.warehouseId()};
            var snapshot=db.queryForList("SELECT p.id,p.name,p.sku,p.unit,p.price,p.min_stock,p.stock,"+quantity+" AS current_stock"+stockBase+" ORDER BY p.id",stockArgs);
            BigDecimal value=BigDecimal.ZERO;long low=0;var idle=new ArrayList<Map<String,Object>>();var alerts=new ArrayList<Map<String,Object>>();
            var movementArgs=new ArrayList<Object>(List.of(from.atStartOfDay(),to.plusDays(1).atStartOfDay()));if(f.warehouseId()!=null)movementArgs.add(f.warehouseId());
            var movement=db.queryForList("SELECT product_id,SUM(CASE WHEN business_type='ISSUE' THEN -quantity WHEN business_type='ISSUE_RETURN' THEN -quantity ELSE 0 END) AS net_issue,COUNT(*) AS events FROM stock_movement WHERE created_at>=? AND created_at<? AND business_type IN ('ISSUE','ISSUE_RETURN')"+(f.warehouseId()==null?"":" AND warehouse_id=?")+" GROUP BY product_id",movementArgs.toArray());
            var byProduct=new HashMap<Long,Map<String,Object>>();for(var row:movement)byProduct.put(num(row,"product_id"),row);
            BigDecimal issueValue=BigDecimal.ZERO;
            for(var p:snapshot){long n=num(p,"current_stock");BigDecimal price=decimal(p.get("price"));value=value.add(price.multiply(BigDecimal.valueOf(n)));
                if(num(p,"stock")<num(p,"min_stock")){low++;if(alerts.size()<20)alerts.add(Map.of("name",p.get("name"),"sku",p.get("sku"),"stock",p.get("stock"),"minimum",p.get("min_stock"),"unit",p.get("unit")));}
                var history=byProduct.get(num(p,"id"));long net=history==null?0:num(history,"net_issue");issueValue=issueValue.add(price.multiply(BigDecimal.valueOf(Math.max(0,net))));
                if(n>0&&history==null&&idle.size()<20)idle.add(Map.of("name",p.get("name"),"sku",p.get("sku"),"quantity",n,"unit",p.get("unit"),"value",price.multiply(BigDecimal.valueOf(n))));
            }
            var warehouseRows=db.queryForList("""
                SELECT w.id,w.name,COALESCE(SUM(s.quantity*p.price),0) AS stock_value
                FROM warehouse w LEFT JOIN (
                    SELECT warehouse_id,product_id,quantity FROM warehouse_stock
                    UNION ALL SELECT 1,id,stock FROM product p0 WHERE NOT EXISTS(SELECT 1 FROM warehouse_stock z WHERE z.product_id=p0.id)
                ) s ON s.warehouse_id=w.id LEFT JOIN product p ON p.id=s.product_id AND p.enabled=TRUE
                GROUP BY w.id,w.name ORDER BY stock_value DESC,w.name
                """);
            result.put("inventory",Map.of("value",value,"lowStock",low,"alerts",alerts,"idle",idle,"warehouses",warehouseRows,"issueValue",issueValue,"consumptionRatio",value.signum()==0?BigDecimal.ZERO:issueValue.divide(value,4,RoundingMode.HALF_UP)));
            if(low>0)recommendations.add(Map.of("id","restock","text","当前全局有 "+low+" 项商品低于安全库存，建议核对在途和待办后补货。"));
            if(!idle.isEmpty())recommendations.add(Map.of("id","idle","text","所选期间存在有结存但无领用/归还记录的商品，建议复核实际需求，不直接认定滞销。"));
        }
        if(budget){
            var rows=db.queryForList("SELECT * FROM department_budget"+(department.isBlank()?"":" WHERE department=?")+" ORDER BY period_start DESC,department,period_kind",department.isBlank()?new Object[]{}:new Object[]{department});
            var selected=new ArrayList<Map<String,Object>>();var enterprise=new EnterpriseProcurement(db);
            for(var r:rows){LocalDate start=EnterpriseProcurement.toDate(r.get("period_start"));String kind=r.get("period_kind").toString();
                LocalDate end=kind.equals("YEAR")?start.plusYears(1):start.plusMonths(1);if(start.isAfter(to)||!end.isAfter(from))continue;
                var usage=enterprise.usage(r.get("department").toString(),start,kind,"");BigDecimal amount=decimal(r.get("amount"));
                r.put("reserved",usage.reserved());r.put("executed",usage.executed());r.put("remaining",amount.subtract(usage.reserved()).subtract(usage.executed()));selected.add(r);
            }
            result.put("budgets",selected);
            if(selected.stream().anyMatch(r->decimal(r.get("remaining")).signum()<=0))recommendations.add(Map.of("id","budget","text","部分预算周期余额不足，建议先确认预算再安排采购。"));
        }
        if(recommendations.isEmpty())recommendations.add(Map.of("id","review","text","当前指标未触发预设异常规则，仍需结合实际业务复核。"));
        result.put("recommendations",recommendations);return result;
    }
    @PostMapping("/analysis")
    Map<String,Object> analyze(Authentication auth,@RequestBody Filter filter){
        var data=collect(accounts.current(auth),filter);
        var hints=(List<?>)data.get("recommendations");var options=new LinkedHashMap<String,String>();
        for(Object v:hints){var row=(Map<?,?>)v;options.put(row.get("id").toString(),row.get("text").toString());}
        var reply=assistant.completeAnalysis("根据给出的业务异常提示，选择最需要优先处理的最多三项。仅返回 JSON 对象 {  \"priorities\": [\"合法提示ID\"] }；禁止添加事实或自行执行。",Map.of("candidates",options));
        var chosen=new LinkedHashSet<String>();boolean valid=false;
        if(reply!=null&&"ready".equals(reply.status()))try{var ids=json.readTree(reply.answer()).path("priorities");if(ids.isArray()&&ids.size()>0&&ids.size()<=3){valid=true;for(var id:ids){if(!options.containsKey(id.asText())){valid=false;break;}chosen.add(id.asText());}}}catch(Exception ignored){}
        return Map.of("status",valid?"model":"system","recommendations",(valid?chosen:options.keySet()).stream().map(options::get).toList());
    }
    private static BigDecimal decimal(Object o){return new BigDecimal(o.toString());}
    private static long num(Map<String,Object> r,String key){return ((Number)r.get(key)).longValue();}
    private static LocalDateTime timestamp(Object o){return o instanceof java.sql.Timestamp t?t.toLocalDateTime():(LocalDateTime)o;}
}
