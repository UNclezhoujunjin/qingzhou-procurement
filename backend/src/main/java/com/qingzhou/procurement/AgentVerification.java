package com.qingzhou.procurement;

import java.math.BigDecimal;
import java.util.*;

/** Deterministic checks of tool outputs against accounting identities and current data. */
final class AgentVerification {
    private final Writes writes;
    private final InventoryAssistantController inventory;
    AgentVerification(Writes writes,InventoryAssistantController inventory){this.writes=writes;this.inventory=inventory;}
    Map<String,Object> verify(Account actor,List<Map<String,Object>> results){
        var checks=new ArrayList<Map<String,Object>>();
        for(int i=0;i<results.size();i++){
            var r=results.get(i);String ref="T"+(i+1),tool=Objects.toString(r.get("tool"),"");
            try{
                if(r.get("verification") instanceof Map<?,?> v){checks.add(check(ref,tool,Objects.toString(v.get("status")),Objects.toString(v.get("message"))));continue;}
                if(r.containsKey("message")&&!Objects.toString(r.get("message"),"").isBlank()){checks.add(check(ref,tool,"partial",Objects.toString(r.get("message"))));continue;}
                switch(tool){
                    case "inspect" -> {
                        if(!(r.get("product") instanceof Map<?,?> p)||!(r.get("facts") instanceof Map<?,?> f)){checks.add(check(ref,tool,"partial","商品尚未明确，需要先确认候选"));break;}
                        long id=num(p,"id");var fresh=inventory.snapshot(actor,id).facts();
                        long warehouseCount=writes.db.queryForObject("SELECT COUNT(*) FROM warehouse_stock WHERE product_id=?",Long.class,id);
                        long warehouse=warehouseCount==0?num(f,"stock"):writes.db.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM warehouse_stock WHERE product_id=?",Long.class,id);
                        long gap=Math.max(0,num(f,"minimum")-num(f,"stock"));
                        long suggested=Math.max(0,gap-num(f,"inbound")-num(f,"pending")-num(f,"approved"));
                        boolean current=List.of("stock","minimum","gap","inbound","pending","approved","suggested").stream().allMatch(k->num(f,k)==num(fresh,k));
                        boolean ok=current&&warehouse==num(f,"stock")&&num(f,"gap")==gap&&num(f,"suggested")==suggested;
                        checks.add(check(ref,tool,ok?(warehouseCount==0?"partial":"verified"):"mismatch",ok?(warehouseCount==0?"补货公式及实时库存一致；暂无分仓记录可交叉核验":"分仓合计、实时库存与补货公式一致"):"库存或补货数据变化／不一致，请重新查询"));
                    }
                    case "plan" -> {
                        if(!(r.get("rows") instanceof List<?> rows)){checks.add(check(ref,tool,"partial","暂无可核验计划"));break;}
                        BigDecimal sum=BigDecimal.ZERO;boolean ok=true,current=true;int refreshed=0;
                        for(var raw:rows){var row=(Map<?,?>)raw;long quantity=num(row,"quantity"),need=num(row,"need");
                            BigDecimal cost=dec(row,"cost");sum=sum.add(cost);
                            ok&=quantity>=0&&quantity<=need&&num(row,"unfilled")==need-quantity&&cost.compareTo(dec(row,"price").multiply(BigDecimal.valueOf(quantity)))==0;
                            if(refreshed++<20){
                                var fresh=inventory.snapshot(actor,num(row,"productId"));
                                current&=num(fresh.facts(),"stock")==num(row,"stock")&&num(fresh.facts(),"minimum")==num(row,"minimum")&&num(fresh.facts(),"inbound")==num(row,"inbound")&&num(fresh.facts(),"pending")==num(row,"pending")&&num(fresh.facts(),"approved")==num(row,"approved")&&dec(fresh.product(),"price").compareTo(dec(row,"price"))==0;
                            }
                        }
                        ok&=sum.compareTo(dec(r,"spent"))==0&&sum.compareTo(dec(r,"effectiveBudget"))<=0&&dec(r,"budget").subtract(sum).compareTo(dec(r,"remaining"))==0;
                        checks.add(check(ref,tool,ok&&current?(rows.size()>20?"partial":"verified"):"mismatch",ok&&current?(rows.size()>20?"全量金额、需求及预算公式一致；已重新读取前20项库存及价格":"逐项金额、总预算、需求上限及当前库存价格均一致"):"计划数据或金额已变化／不一致，请重新生成"));
                    }
                    case "quotes" -> {
                        if(!(r.get("quotes") instanceof List<?> rows)){checks.add(check(ref,tool,"partial","商品或报价尚未确定"));break;}
                        boolean ok=true;for(var raw:rows){var row=(Map<?,?>)raw;ok&=dec(row,"unit_price").multiply(dec(r,"quantity")).compareTo(dec(row,"total"))==0;}
                        checks.add(check(ref,tool,ok?"partial":"mismatch",ok?"报价金额公式已核对；报价与实际供货仍需人工确认":"报价金额与单价数量不一致"));
                    }
                    case "finance" -> {
                        if(r.get("metrics") instanceof Map<?,?> m){
                            boolean ok=dec(m,"net_amount").compareTo(dec(m,"paid").add(dec(m,"outstanding")).subtract(dec(m,"overpaid")))==0;
                            checks.add(check(ref,tool,ok?"verified":"mismatch",ok?"净应付=净已付+待付-多付，汇总恒等式已核对":"财务汇总恒等式不一致"));
                        }else checks.add(check(ref,tool,"partial","当前角色无财务查询权限或无可核验数据"));
                    }
                    default -> checks.add(check(ref,tool,"partial","该工具返回授权查询结果，未进行独立数值复核"));
                }
            }catch(RuntimeException e){checks.add(check(ref,tool,"partial","当前无法完成独立复核，请核对原始结果"));}
        }
        boolean mismatch=checks.stream().anyMatch(c->"mismatch".equals(c.get("status")));
        boolean verified=!checks.isEmpty()&&checks.stream().allMatch(c->"verified".equals(c.get("status")));
        return Map.of("status",mismatch?"mismatch":verified?"verified":"partial","checks",checks);
    }
    private static Map<String,Object> check(String ref,String tool,String status,String message){return Map.of("ref",ref,"tool",tool,"status",status,"message",message);}
    private static long num(Map<?,?> map,String key){return ((Number)map.get(key)).longValue();}
    private static BigDecimal dec(Map<?,?> map,String key){return new BigDecimal(map.get(key).toString());}
}
