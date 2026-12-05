package com.qingzhou.procurement;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** One authoritative settlement calculation shared by detail, workspace, and the read-only agent. */
final class FinanceQuery {
    private final JdbcTemplate db;
    FinanceQuery(JdbcTemplate db){this.db=db;}
    static final Set<String> STATUSES=Set.of("ALL","NO_RECEIPT","UNRECONCILED","AWAITING_INVOICE","UNPAID","PARTIAL","PAID","EXCEPTION","PAYMENT_PENDING");
    static void readAccess(Account a){a.require("ADMIN","BUYER","FINANCE");}
    static void financialAccess(Account a){a.require("ADMIN","FINANCE");}
    static String status(BigDecimal due,BigDecimal invoice,BigDecimal paid,boolean hadReceipt,boolean matched){
        if(invoice.compareTo(due)>0||paid.compareTo(due)>0||paid.compareTo(invoice)>0)return "EXCEPTION";
        if(!hadReceipt)return "NO_RECEIPT";
        if(!matched)return "UNRECONCILED";
        if(paid.compareTo(due)==0)return "PAID";
        if(paid.signum()>0)return "PARTIAL";
        if(invoice.compareTo(due)<0)return "AWAITING_INVOICE";
        return "UNPAID";
    }
    record Filter(String q,String status,Long supplierId,LocalDate from,LocalDate to){
        Filter{
            q=Objects.toString(q,"").strip();status=Objects.toString(status,"ALL");
            if(q.length()>100||!STATUSES.contains(status)||supplierId!=null&&supplierId<=0||from!=null&&to!=null&&from.isAfter(to))
                throw new BusinessError(400,"财务筛选条件无效");
        }
    }
    private static final String CTE="""
        WITH net AS (SELECT order_id,SUM(unit_price*quantity) AS order_amount,
            SUM(unit_price*(received_quantity-returned_quantity)) AS net_amount,SUM(received_quantity) AS received
            FROM order_line GROUP BY order_id),
        inv AS (SELECT order_id,SUM(amount) AS amount FROM finance_invoice GROUP BY order_id),
        pay AS (SELECT order_id,SUM(amount) AS amount FROM finance_payment GROUP BY order_id),
        adj AS (SELECT order_id,COUNT(*) AS adjustment_count,SUM(CASE WHEN kind='INVOICE_CREDIT' THEN amount ELSE 0 END) AS credited,
            SUM(CASE WHEN kind IN ('REFUND','PAYMENT_REVERSAL') THEN amount ELSE 0 END) AS reversed FROM finance_adjustment GROUP BY order_id),
        amounts AS (SELECT o.id,o.number,o.supplier_id,s.name AS supplier_name,o.fulfillment_status,o.created_at,o.version,
            COALESCE(n.order_amount,0) AS order_amount,COALESCE(n.net_amount,0) AS net_amount,COALESCE(n.received,0) AS received,
            COALESCE(i.amount,0)-COALESCE(a.credited,0) AS invoiced,COALESCE(p.amount,0)-COALESCE(a.reversed,0) AS paid,
            r.order_version AS reconciliation_version,r.net_amount AS reconciliation_amount,r.due_date,
            r.adjustment_count AS reconciled_adjustments,COALESCE(a.adjustment_count,0) AS adjustment_count
            FROM purchase_order o JOIN supplier s ON s.id=o.supplier_id
            LEFT JOIN net n ON n.order_id=o.id LEFT JOIN inv i ON i.order_id=o.id LEFT JOIN pay p ON p.order_id=o.id
            LEFT JOIN adj a ON a.order_id=o.id LEFT JOIN finance_reconciliation r ON r.order_id=o.id),
        settlements AS (SELECT amounts.*,net_amount-paid AS remaining,
            CASE WHEN invoiced>net_amount OR paid>net_amount OR paid>invoiced THEN 'EXCEPTION'
                 WHEN received=0 THEN 'NO_RECEIPT'
                 WHEN reconciliation_version IS NULL OR reconciliation_version<>version OR reconciliation_amount<>net_amount OR reconciled_adjustments<>adjustment_count THEN 'UNRECONCILED'
                 WHEN paid=net_amount THEN 'PAID' WHEN paid>0 THEN 'PARTIAL'
                 WHEN invoiced<net_amount THEN 'AWAITING_INVOICE' ELSE 'UNPAID' END AS status
            FROM amounts)
        """;
    private record Condition(String sql,List<Object> values){}
    private Condition condition(Filter f){
        var conditions=new ArrayList<String>();var args=new ArrayList<Object>();
        if(!f.q().isBlank()){conditions.add("(LOWER(number) LIKE ? OR LOWER(supplier_name) LIKE ?)");String q="%"+f.q().toLowerCase(Locale.ROOT)+"%";args.add(q);args.add(q);}
        if("PAYMENT_PENDING".equals(f.status()))conditions.add("status IN ('UNPAID','PARTIAL')");
        else if(!"ALL".equals(f.status())){conditions.add("status=?");args.add(f.status());}
        if(f.supplierId()!=null){conditions.add("supplier_id=?");args.add(f.supplierId());}
        if(f.from()!=null){conditions.add("created_at>=?");args.add(f.from().atStartOfDay());}
        if(f.to()!=null){conditions.add("created_at<?");args.add(f.to().plusDays(1).atStartOfDay());}
        return new Condition(conditions.isEmpty()?"":" WHERE "+String.join(" AND ",conditions),args);
    }
    private Map<String,Object> aggregate(Condition c){
        var args=new ArrayList<Object>();args.add(SupplierQuotes.today());args.addAll(c.values());
        return db.queryForMap(CTE+"""
            SELECT COUNT(*) AS total,COALESCE(SUM(net_amount),0) AS net_amount,
              COALESCE(SUM(invoiced),0) AS invoiced, COALESCE(SUM(paid),0) AS paid,
              COALESCE(SUM(CASE WHEN remaining>0 THEN remaining ELSE 0 END),0) AS outstanding,
              COALESCE(SUM(CASE WHEN remaining<0 THEN -remaining ELSE 0 END),0) AS overpaid,
              COALESCE(SUM(CASE WHEN status='UNRECONCILED' THEN 1 ELSE 0 END),0) AS unreconciled,
              COALESCE(SUM(CASE WHEN status='AWAITING_INVOICE' THEN 1 ELSE 0 END),0) AS awaiting_invoice,
              COALESCE(SUM(CASE WHEN status IN ('UNPAID','PARTIAL') THEN 1 ELSE 0 END),0) AS awaiting_payment,
              COALESCE(SUM(CASE WHEN status='EXCEPTION' THEN 1 ELSE 0 END),0) AS exceptions,
              COALESCE(SUM(CASE WHEN status='PAID' THEN 1 ELSE 0 END),0) AS settled,
              COALESCE(SUM(CASE WHEN remaining>0 AND due_date<? THEN 1 ELSE 0 END),0) AS overdue,
              COALESCE(SUM(CASE WHEN remaining>0 AND due_date IS NULL THEN 1 ELSE 0 END),0) AS unscheduled
            FROM settlements
            """+c.sql(),args.toArray());
    }
    Map<String,Object> browse(Account actor,Filter filter,int page,int size){
        readAccess(actor);if(page<1||page>100000||size<1||size>100)throw new BusinessError(400,"分页参数无效");
        var c=condition(filter);var metrics=aggregate(c);long total=((Number)metrics.get("total")).longValue();
        var args=new ArrayList<>(c.values());args.add(size);args.add((long)(page-1)*size);
        var items=db.queryForList(CTE+"SELECT * FROM settlements"+c.sql()+" ORDER BY created_at DESC,id LIMIT ? OFFSET ?",args.toArray());
        return Map.of("items",items,"total",total,"page",page,"size",size,"metrics",metrics,
            "suppliers",db.queryForList("SELECT DISTINCT s.id,s.name FROM supplier s JOIN purchase_order o ON o.supplier_id=s.id ORDER BY s.name,s.id"));
    }
    List<Map<String,Object>> exportRows(Account actor,Filter filter){
        readAccess(actor);var c=condition(filter);
        var rows=db.queryForList(CTE+"SELECT * FROM settlements"+c.sql()+" ORDER BY created_at DESC,id LIMIT 5001",c.values().toArray());
        if(rows.size()>5000)throw new BusinessError(400,"财务报表最多导出 5000 笔，请缩小筛选范围");
        return rows;
    }
    Map<String,Object> report(Account actor,String question){
        if(!actor.is("ADMIN","FINANCE","BUYER"))return Map.of("tool","finance","title","采购财务分析","message","当前角色无采购财务查看权限。");
        var today=SupplierQuotes.today();LocalDate from=null,to=null;
        if(question.matches(".*(本月|这个月|当月).*")){from=today.withDayOfMonth(1);to=today;}
        else if(question.matches(".*(上月|上个月).*")){from=today.minusMonths(1).withDayOfMonth(1);to=today.withDayOfMonth(1).minusDays(1);}
        var c=condition(new Filter("","ALL",null,from,to));var metrics=aggregate(c);
        var args=new ArrayList<Object>();args.add(today);args.addAll(c.values());
        var supplierRows=db.queryForList(CTE+"""
            SELECT supplier_id,supplier_name,COALESCE(SUM(CASE WHEN remaining>0 THEN remaining ELSE 0 END),0) AS outstanding,
             COALESCE(SUM(CASE WHEN remaining>0 AND due_date<? THEN 1 ELSE 0 END),0) AS overdue,
             COALESCE(SUM(CASE WHEN status='EXCEPTION' THEN 1 ELSE 0 END),0) AS exceptions
            FROM settlements
            """+c.sql()+" GROUP BY supplier_id,supplier_name ORDER BY overdue DESC,exceptions DESC,outstanding DESC,supplier_id LIMIT 20",args.toArray());
        var exceptions=db.queryForList(CTE+"SELECT id,number,supplier_name,net_amount,invoiced,paid,remaining FROM settlements"+c.sql()+
            (c.sql().isEmpty()?" WHERE ":" AND ")+"status='EXCEPTION' ORDER BY created_at DESC,id LIMIT 20",c.values().toArray());
        String scope=from==null?"全部订单（截至当前账面）":from+" 至 "+to+" 创建的订单（截至当前账面）";
        String message=scope+"：净应付 "+metrics.get("net_amount")+" 元，净已付款 "+metrics.get("paid")+" 元，尚待支付 "+metrics.get("outstanding")+" 元；待对账 "+metrics.get("unreconciled")+" 笔，待开票 "+metrics.get("awaiting_invoice")+" 笔，异常 "+metrics.get("exceptions")+" 笔，已设付款期限且逾期 "+metrics.get("overdue")+" 笔。未设置账期 "+metrics.get("unscheduled")+" 笔，不计为逾期。";
        var recommendations=new ArrayList<String>();
        if(((Number)metrics.get("exceptions")).longValue()>0)recommendations.add("优先核对异常订单的原始发票、退货及付款凭证，按实际业务登记调整，重新对账后再付款。");
        if(((Number)metrics.get("overdue")).longValue()>0)recommendations.add("优先联系账期已到的供应商，核实资金安排与未付金额；逾期并不代表已收到催款。");
        if(((Number)metrics.get("unscheduled")).longValue()>0)recommendations.add("为未设付款期限的应付订单补充经确认的账期，避免漏记逾期。");
        if(((Number)metrics.get("unreconciled")).longValue()>0)recommendations.add("跟进待对账收货，避免以订单全额替代净收货金额。");
        if(recommendations.isEmpty())recommendations.add("当前筛选范围内无上述异常提示；仍需按原始凭证核实实际结算。");
        return Map.of("tool","finance","title","采购财务分析","summary",message,"scope",scope,"metrics",metrics,"rows",supplierRows,"exceptionOrders",exceptions,"recommendations",recommendations,
            "source","采购订单、净收货、发票与付款及调整记录；供应商样本最多20项，汇总金额为全筛选范围。");
    }
}
