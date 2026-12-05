package com.qingzhou.procurement;

import java.time.LocalDate;
import java.util.*;

/** Read-only business tools. All scope decisions come from the authenticated account. */
final class AgentBusinessSearch {
    private final Writes writes;
    AgentBusinessSearch(Writes writes){this.writes=writes;}

    record Filter(String tool,String query,String status,int days){}
    private static final Set<String> REQUEST_STATES=Set.of("PENDING","APPROVED","REJECTED","ORDERED","RECEIVED","WITHDRAWN","CLOSED");
    private static final Set<String> ORDER_STATES=Set.of("OPEN","PARTIAL","RECEIVED","RETURNED","CANCELLED","TERMINATED");

    static Filter filter(String tool,String query,String question,Filter previous){
        boolean follow=previous!=null&&tool.equals(previous.tool())&&isFollowup(question);
        String keyword=query.strip();
        if(keyword.isBlank()&&follow)keyword=Objects.toString(previous.query(),"");
        if(keyword.length()>80)keyword="";
        String status=question.contains("全部状态")?"":question.contains("待审批")?"PENDING":
            question.contains("待下单")?"APPROVED":question.contains("已驳回")?"REJECTED":
            question.contains("待收货")||question.contains("未收货")?"OPEN":question.contains("部分收货")?"PARTIAL":
            question.contains("已收货")||question.contains("已入库")?"RECEIVED":
            question.contains("已取消")?"CANCELLED":question.contains("已撤回")?"WITHDRAWN":question.contains("已关闭")?"CLOSED":
            question.contains("已终止")?"TERMINATED":question.contains("已退货")?"RETURNED":question.contains("已下单")?"ORDERED":"";
        if(status.isEmpty()&&follow&&!question.contains("全部状态"))status=Objects.toString(previous.status(),"");
        if(!(tool.equals("requests")?REQUEST_STATES:ORDER_STATES).contains(status))status="";
        int days=question.contains("不限时间")||question.contains("全部时间")?0:question.matches(".*(?:30\\s*天|一个月|近一月).*")?30:
            question.matches(".*(?:7\\s*天|一周|本周).*")?7:follow?previous.days():0;
        if(days!=7&&days!=30)days=0;
        return new Filter(tool,keyword,tool.equals("suppliers")?"":status,tool.equals("suppliers")?0:days);
    }
    static boolean isFollowup(String q){
        return q.matches(".*(?:其中|刚才|这些|那批|这批|上述|它们|接着|再筛选).*")||
            q.matches("^(?:那|那么)?(?:总金额|合计金额|一共多少|有多少笔|哪些待审批|哪些待收货|金额是多少|哪家交期最短|哪家最快|最近[0-9]+天呢|近[0-9]+天呢).*");
    }
    static boolean sameTopic(String tool,String question){
        if(question.contains("供应商")&&!tool.equals("suppliers"))return false;
        if(question.contains("采购订单")&&!tool.equals("orders"))return false;
        if((question.contains("采购申请")||question.contains("采购记录"))&&!tool.equals("requests"))return false;
        return true;
    }
    private static String scope(Account a){
        return a.is("EMPLOYEE")?"仅本人申请":a.is("MANAGER")?"本部门及明确指派给本人审批的申请":"当前角色可见的全部记录";
    }
    Map<String,Object> records(Account actor,Filter filter,List<Long> productIds){
        return records(actor,filter,productIds,false);
    }
    Map<String,Object> records(Account actor,Filter filter,List<Long> productIds,boolean verify){
        boolean orders=filter.tool().equals("orders");
        String tool=filter.tool(),title=orders?"采购订单检索":"采购申请检索";
        if(orders&&!actor.is("ADMIN","BUYER","WAREHOUSE","FINANCE"))
            return Map.of("tool",tool,"title",title,"message","采购订单仅向管理员、采购和仓储角色开放。");
        String alias=orders?"o":"r";
        String line=orders?"order_line":"request_line",foreign=orders?"order_id":"request_id";
        String state="CASE WHEN "+alias+".lifecycle_state='ACTIVE' THEN "+alias+(orders?".fulfillment_status":".status")+" ELSE "+alias+".lifecycle_state END";
        String from=orders?" FROM purchase_order o JOIN purchase_request r ON r.id=o.request_id JOIN supplier s ON s.id=o.supplier_id":
            " FROM purchase_request r JOIN app_user u ON u.id=r.applicant_id";
        String where=" WHERE 1=1";
        var args=new ArrayList<Object>();
        if(!orders){
            if(actor.is("EMPLOYEE")){where+=" AND r.applicant_id=?";args.add(actor.id());}
            else if(actor.is("MANAGER")){where+=" AND (u.department=? OR r.approver_id=? OR EXISTS (SELECT 1 FROM request_approval_step s WHERE s.request_id=r.id AND s.approver_id=? AND s.state IN ('APPROVED','REJECTED')))";args.add(actor.department());args.add(actor.id());args.add(actor.id());}
        }
        if(!filter.status().isEmpty()){where+=" AND ("+state+")=?";args.add(filter.status());}
        if(filter.days()>0){var end=LocalDate.now().plusDays(1).atStartOfDay();where+=" AND "+alias+".created_at>=? AND "+alias+".created_at<?";args.add(end.minusDays(filter.days()));args.add(end);}
        if(!filter.query().isBlank()){
            String p=BrowseController.pattern(filter.query());
            String ids=productIds.isEmpty()?"":" OR l.product_id IN ("+String.join(",",Collections.nCopies(productIds.size(),"?"))+")";
            where+=" AND (LOWER("+alias+".number) LIKE ? ESCAPE '!' OR "+(orders?"LOWER(s.name)":"LOWER(u.department)")+" LIKE ? ESCAPE '!' OR EXISTS (SELECT 1 FROM "+line+" l WHERE l."+foreign+"="+alias+".id AND (LOWER(l.product_name) LIKE ? ESCAPE '!' OR LOWER(l.sku) LIKE ? ESCAPE '!'"+ids+")))";
            args.addAll(List.of(p,p,p,p));
            args.addAll(productIds);
        }
        String amount="COALESCE((SELECT SUM(l.quantity*l.unit_price) FROM "+line+" l WHERE l."+foreign+"="+alias+".id),0)";
        var summary=writes.db.queryForMap("SELECT COUNT(*) AS total,COALESCE(SUM("+amount+"),0) AS amount"+from+where,args.toArray());
        var rows=writes.db.queryForList("SELECT "+alias+".number AS number,"+state+" AS state,"+amount+" AS amount,"+alias+".created_at AS created_at, "+(orders?"s.name AS counterpart":"u.department AS counterpart")+
            ",(SELECT MIN(l.product_name) FROM "+line+" l WHERE l."+foreign+"="+alias+".id) AS product_name,(SELECT COUNT(*) FROM "+line+" l WHERE l."+foreign+"="+alias+".id) AS line_count"+
            from+where+" ORDER BY "+alias+".created_at DESC,"+alias+".id DESC LIMIT 20",args.toArray());
        var result=new LinkedHashMap<String,Object>();result.put("tool",tool);result.put("title",title);result.putAll(summary);result.put("rows",rows);
        result.put("scope",orders?"当前角色可见的采购订单":scope(actor));result.put("source",orders?"采购订单及历史订单明细":"采购申请及历史申请明细");result.put("filter",filter);
        if(!productIds.isEmpty()){
            var productArgs=new ArrayList<Object>(args);productArgs.addAll(productIds);
            String marks=String.join(",",Collections.nCopies(productIds.size(),"?"));
            result.put("productTotals",writes.db.queryForList("SELECT detail.sku,detail.product_name,detail.unit,SUM(detail.quantity) AS quantity,SUM(detail.quantity*detail.unit_price) AS amount"+from+
                " JOIN "+line+" detail ON detail."+foreign+"="+alias+".id"+where+" AND detail.product_id IN ("+marks+") GROUP BY detail.sku,detail.product_name,detail.unit ORDER BY detail.sku",productArgs.toArray()));
        }
        if(verify){
            var check=writes.db.queryForMap("SELECT COUNT(DISTINCT "+alias+".id) AS total,COALESCE(SUM(detail.quantity*detail.unit_price),0) AS amount"+from+
                " LEFT JOIN "+line+" detail ON detail."+foreign+"="+alias+".id"+where,args.toArray());
            boolean ok=new java.math.BigDecimal(summary.get("amount").toString()).compareTo(new java.math.BigDecimal(check.get("amount").toString()))==0
                &&((Number)summary.get("total")).longValue()==((Number)check.get("total")).longValue();
            result.put("verification",Map.of("status",ok?"verified":"mismatch","message",ok?"整单金额与明细独立聚合、单据数量一致":"两次聚合结果不一致，数据可能在查询期间变化，请重新查询"));
        }
        return result;
    }

    Map<String,Object> suppliers(Account actor,Filter filter){
        if(!actor.is("ADMIN","BUYER"))return Map.of("tool","suppliers","title","供应商对比","message","供应商分析仅向管理员和采购角色开放。");
        var args=new ArrayList<Object>();
        String where="";
        if(!filter.query().isBlank()){
            var terms=Arrays.stream(filter.query().split("[,，、]")).map(String::strip).filter(q->!q.isEmpty()).limit(3).toList();
            if(!terms.isEmpty()){
                where=" WHERE ("+String.join(" OR ",Collections.nCopies(terms.size(),"LOWER(s.name) LIKE ? ESCAPE '!'"))+")";
                terms.forEach(q->args.add(BrowseController.pattern(q)));
            }
        }
        var rows=writes.db.queryForList("""
            SELECT s.name,s.lead_time_days,
              (SELECT COUNT(*) FROM product p WHERE p.supplier_id=s.id AND p.enabled=TRUE) AS product_count,
              (SELECT COUNT(*) FROM purchase_order o WHERE o.supplier_id=s.id AND o.lifecycle_state='ACTIVE') AS order_count,
              (SELECT COUNT(*) FROM purchase_order o WHERE o.supplier_id=s.id AND o.lifecycle_state='ACTIVE' AND o.fulfillment_status='RECEIVED') AS received_count,
              COALESCE((SELECT SUM(l.quantity*l.unit_price) FROM order_line l JOIN purchase_order o ON o.id=l.order_id WHERE o.supplier_id=s.id AND o.lifecycle_state='ACTIVE'),0) AS amount
            FROM supplier s
            """+where+" ORDER BY CASE WHEN s.lead_time_days IS NULL THEN 1 ELSE 0 END,s.lead_time_days,s.id LIMIT 20",args.toArray());
        String summary=rows.isEmpty()?"暂无匹配数据。":rows.get(0).get("lead_time_days")==null?"匹配供应商均未登记交期，无法判断交期优势。":
            "登记交期最短："+rows.get(0).get("name")+"（"+rows.get(0).get("lead_time_days")+" 天）。采购仍需核对适供商品及最新报价。";
        return Map.of("tool","suppliers","title","供应商对比","rows",rows,"filter",filter,"summary",summary,
            "source","供应商档案、启用商品、有效采购订单及订单明细",
            "scope","按登记交期升序，未知交期排末；历史订单金额与已收货单数不代表报价或准时交付率。最多展示20家。");
    }
}
