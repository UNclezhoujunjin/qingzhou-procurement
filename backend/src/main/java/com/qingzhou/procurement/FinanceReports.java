package com.qingzhou.procurement;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Monthly movements, not order-cohort snapshots. Undated legacy receipt amounts are explicit. */
@RestController @RequestMapping("/api/finance/reports")
class FinanceReports {
    private final Accounts accounts;private final Writes writes;
    FinanceReports(Accounts accounts,Writes writes){this.accounts=accounts;this.writes=writes;}
    private Account actor(Authentication auth){var a=accounts.current(auth);FinanceQuery.readAccess(a);return a;}
    private static final String EVENTS="""
        WITH tracked AS (SELECT m.order_line_id,SUM(m.quantity) AS quantity
          FROM stock_movement m JOIN fulfillment_event e ON e.id=m.event_id
          WHERE m.order_line_id IS NOT NULL AND e.kind IN ('RECEIPT','PURCHASE_RETURN') GROUP BY m.order_line_id),
        events AS (
          SELECT o.supplier_id,CAST(o.created_at AS DATE) AS event_date,'PURCHASE' AS kind,SUM(l.unit_price*l.quantity) AS amount
          FROM purchase_order o JOIN order_line l ON l.order_id=o.id GROUP BY o.id,o.supplier_id,o.created_at
          UNION ALL SELECT o.supplier_id,CAST(e.created_at AS DATE),CASE WHEN e.kind='RECEIPT' THEN 'RECEIPT' ELSE 'RETURN' END,
            SUM(ABS(m.quantity)*l.unit_price)
          FROM fulfillment_event e JOIN purchase_order o ON o.id=e.order_id JOIN stock_movement m ON m.event_id=e.id
          JOIN order_line l ON l.id=m.order_line_id AND l.order_id=o.id WHERE e.kind IN ('RECEIPT','PURCHASE_RETURN')
          GROUP BY o.supplier_id,e.id,e.created_at,e.kind
          UNION ALL SELECT o.supplier_id,h.receipt_date,'LEGACY_RECEIPT',h.quantity*l.unit_price
          FROM finance_legacy_receipt_snapshot h JOIN order_line l ON l.id=h.order_line_id JOIN purchase_order o ON o.id=l.order_id
          UNION ALL SELECT o.supplier_id,CAST(NULL AS DATE),'LEGACY_RECEIPT',
            (l.received_quantity-l.returned_quantity-COALESCE(t.quantity,0)-COALESCE(h.quantity,0))*l.unit_price
          FROM purchase_order o JOIN order_line l ON l.order_id=o.id LEFT JOIN tracked t ON t.order_line_id=l.id
          LEFT JOIN finance_legacy_receipt_snapshot h ON h.order_line_id=l.id
          WHERE l.received_quantity-l.returned_quantity<>COALESCE(t.quantity,0)+COALESCE(h.quantity,0)
          UNION ALL SELECT supplier_id,invoice_date,'INVOICE',amount FROM finance_invoice
          UNION ALL SELECT o.supplier_id,p.payment_date,'PAYMENT',p.amount FROM finance_payment p JOIN purchase_order o ON o.id=p.order_id
          UNION ALL SELECT o.supplier_id,a.adjustment_date,a.kind,a.amount FROM finance_adjustment a JOIN purchase_order o ON o.id=a.order_id
        ), period AS (SELECT supplier_id,kind,event_date,amount,
          CASE WHEN event_date>=? AND event_date<? THEN amount ELSE 0 END AS movement,
          CASE WHEN event_date<? THEN amount ELSE 0 END AS opening,
          CASE WHEN event_date<? THEN amount ELSE 0 END AS closing FROM events)
        """;
    private Map<String,Object> statement(String month,Long supplierId){
        YearMonth ym;try{if(!month.matches("\\d{4}-\\d{2}"))throw new IllegalArgumentException();ym=YearMonth.parse(month);if(ym.getYear()<1900||ym.getYear()>2100)throw new IllegalArgumentException();}catch(Exception e){throw new BusinessError(400,"月份必须为 YYYY-MM");}
        if(supplierId!=null&&supplierId<=0)throw new BusinessError(400,"供应商无效");
        var from=ym.atDay(1);var end=ym.plusMonths(1).atDay(1);
        var args=new ArrayList<Object>(List.of(from,end,from,end));if(supplierId!=null)args.add(supplierId);
        var rows=writes.db.queryForList(EVENTS+"""
          SELECT s.id AS supplier_id,s.name AS supplier_name,
            SUM(CASE WHEN p.kind='PURCHASE' THEN p.movement ELSE 0 END) AS purchase_amount,
            SUM(CASE WHEN p.kind IN ('RECEIPT','LEGACY_RECEIPT') THEN p.movement ELSE 0 END) AS receipt_amount,
            SUM(CASE WHEN p.kind='RETURN' THEN p.movement ELSE 0 END) AS return_amount,
            SUM(CASE WHEN p.kind='INVOICE' THEN p.movement ELSE 0 END) AS invoice_amount,
            SUM(CASE WHEN p.kind='INVOICE_CREDIT' THEN p.movement ELSE 0 END) AS credit_amount,
            SUM(CASE WHEN p.kind='PAYMENT' THEN p.movement ELSE 0 END) AS payment_amount,
            SUM(CASE WHEN p.kind='REFUND' THEN p.movement ELSE 0 END) AS refund_amount,
            SUM(CASE WHEN p.kind='PAYMENT_REVERSAL' THEN p.movement ELSE 0 END) AS reversal_amount,
            SUM(CASE WHEN p.kind IN ('RECEIPT','LEGACY_RECEIPT','REFUND','PAYMENT_REVERSAL') THEN p.opening WHEN p.kind IN ('RETURN','PAYMENT') THEN -p.opening ELSE 0 END) AS opening_payable,
            SUM(CASE WHEN p.kind IN ('RECEIPT','LEGACY_RECEIPT','REFUND','PAYMENT_REVERSAL') THEN p.closing WHEN p.kind IN ('RETURN','PAYMENT') THEN -p.closing ELSE 0 END) AS closing_payable,
            SUM(CASE WHEN p.kind='LEGACY_RECEIPT' AND p.event_date IS NULL THEN p.amount ELSE 0 END) AS undated_legacy
          FROM period p JOIN supplier s ON s.id=p.supplier_id
          """+(supplierId==null?"":" WHERE s.id=?")+" GROUP BY s.id,s.name ORDER BY s.name,s.id LIMIT 1001",args.toArray());
        if(rows.size()>1000)throw new BusinessError(400,"供应商过多，请指定供应商查询");
        return Map.of("month",month,"from",from,"to",end.minusDays(1),"items",rows,"scope","采购按下单日；收退按收退事件日期；发票、付款、调整按凭证日期。期初/期末应付为有日期的净收货减净付款；无可确认日期的历史收货单列，不计入月份余额。");
    }
    @GetMapping("/supplier-statement") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> statement(Authentication auth,@RequestParam String month,@RequestParam(required=false)Long supplierId){actor(auth);return statement(month,supplierId);}
    private static final List<String> STATEMENT_KEYS=List.of("supplier_name","opening_payable","purchase_amount","receipt_amount","return_amount","invoice_amount","credit_amount","payment_amount","refund_amount","reversal_amount","closing_payable","undated_legacy");
    private static final List<String> STATEMENT_HEADERS=List.of("供应商","期初应付","采购下单","收货","退货","发票","红冲","付款","退款","付款冲销","期末应付","无日期历史净收货");
    @GetMapping("/supplier-statement.xlsx") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    ResponseEntity<byte[]> statementExport(Authentication auth,@RequestParam String month,@RequestParam(required=false)Long supplierId){
        actor(auth);var report=statement(month,supplierId);
        @SuppressWarnings("unchecked") var rows=(List<Map<String,Object>>)report.get("items");
        try(var book=new XSSFWorkbook()){sheet(book,"供应商月度对账",STATEMENT_HEADERS,rows,STATEMENT_KEYS);
            var info=book.createSheet("口径说明");info.createRow(0).createCell(0).setCellValue("月份："+month);info.createRow(1).createCell(0).setCellValue(report.get("scope").toString());info.setColumnWidth(0,18000);
            return download(book,"supplier-statement-"+month+".xlsx");}
        catch(java.io.IOException e){throw new IllegalStateException("无法生成对账单",e);}
    }
    private static String age(Map<String,Object> row,LocalDate today){
        if(decimal(row,"remaining").signum()<=0)return "无待付";
        if(row.get("due_date")==null)return "未设账期";
        long days=ChronoUnit.DAYS.between(LocalDate.parse(row.get("due_date").toString()),today);
        return days<=0?"未到期":days<=30?"逾期1-30天":days<=60?"逾期31-60天":days<=90?"逾期61-90天":"逾期90天以上";
    }
    private static BigDecimal decimal(Map<String,Object> row,String key){return new BigDecimal(Objects.toString(row.get(key),"0"));}
    private static final Map<String,String> STATUS=Map.of("NO_RECEIPT","未收货","UNRECONCILED","待对账","AWAITING_INVOICE","待开票","UNPAID","待付款","PARTIAL","部分付款","PAID","当前净收货已结清","EXCEPTION","财务差异");
    private static Map<String,BigDecimal> aging(List<Map<String,Object>> rows,LocalDate today){
        var buckets=new LinkedHashMap<String,BigDecimal>();
        for(String name:List.of("未设账期","未到期","逾期1-30天","逾期31-60天","逾期61-90天","逾期90天以上"))buckets.put(name,BigDecimal.ZERO);
        for(var row:rows){String bucket=age(row,today);if(buckets.containsKey(bucket))buckets.merge(bucket,decimal(row,"remaining"),BigDecimal::add);}
        return buckets;
    }
    @GetMapping("/aging") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> agingReport(Authentication auth,@RequestParam(defaultValue="")String q,@RequestParam(defaultValue="ALL")String status,
        @RequestParam(required=false)Long supplierId,@RequestParam(required=false)LocalDate from,@RequestParam(required=false)LocalDate to){
        var a=actor(auth);var rows=new FinanceQuery(writes.db).exportRows(a,new FinanceQuery.Filter(q,status,supplierId,from,to));var today=SupplierQuotes.today();
        return Map.of("asOf",today,"buckets",aging(rows,today),"orderCount",rows.size(),"scope","当前账面待付金额，按订单日期及当前筛选范围；未设置付款期限单列，多付不计入账龄。");
    }
    @GetMapping("/settlement.xlsx") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    ResponseEntity<byte[]> settlementExport(Authentication auth,@RequestParam(defaultValue="")String q,@RequestParam(defaultValue="ALL")String status,
        @RequestParam(required=false)Long supplierId,@RequestParam(required=false)LocalDate from,@RequestParam(required=false)LocalDate to){
        var a=actor(auth);var rows=new FinanceQuery(writes.db).exportRows(a,new FinanceQuery.Filter(q,status,supplierId,from,to));
        var today=SupplierQuotes.today();var buckets=aging(rows,today);
        for(var row:rows){row.put("aging",age(row,today));row.put("status_label",STATUS.getOrDefault(row.get("status").toString(),row.get("status").toString()));}
        try(var book=new XSSFWorkbook()){
            sheet(book,"采购结算明细",List.of("订单编号","供应商","下单时间","订单金额","净应付","净开票","净已付","待付或多付","付款期限","账龄","结算状态"),rows,
                List.of("number","supplier_name","created_at","order_amount","net_amount","invoiced","paid","remaining","due_date","aging","status_label"));
            var summaries=new ArrayList<Map<String,Object>>();buckets.forEach((k,v)->summaries.add(Map.of("bucket",k,"amount",v)));
            sheet(book,"应付账龄",List.of("账龄","未付金额"),summaries,List.of("bucket","amount"));
            var info=book.createSheet("口径说明");info.createRow(0).createCell(0).setCellValue("统计日："+today+"；订单日期筛选："+Objects.toString(from,"不限")+" 至 "+Objects.toString(to,"不限"));
            info.createRow(1).createCell(0).setCellValue("净额为导出时当前账面金额；账龄按已设置付款期限计算，未设置单列。负差额代表多付，未计入待付账龄。");info.setColumnWidth(0,19000);
            return download(book,"finance-settlement.xlsx");
        }catch(java.io.IOException e){throw new IllegalStateException("无法生成财务报表",e);}
    }
    private static void sheet(XSSFWorkbook book,String title,List<String> headers,List<Map<String,Object>> rows,List<String> keys){
        var sheet=book.createSheet(title);var head=sheet.createRow(0);var style=book.createCellStyle();var font=book.createFont();font.setBold(true);style.setFont(font);
        var amountStyle=book.createCellStyle();amountStyle.setDataFormat(book.createDataFormat().getFormat("0.00"));
        for(int i=0;i<headers.size();i++){var c=head.createCell(i);c.setCellValue(headers.get(i));c.setCellStyle(style);sheet.setColumnWidth(i,5600);}
        for(int i=0;i<rows.size();i++){var row=sheet.createRow(i+1);for(int col=0;col<keys.size();col++){
            var cell=row.createCell(col);var value=rows.get(i).get(keys.get(col));
            if(value instanceof BigDecimal number&&number.precision()<=15){cell.setCellValue(number.doubleValue());cell.setCellStyle(amountStyle);}
            else if(value!=null)cell.setCellValue(value.toString());
        }}sheet.createFreezePane(0,1);
    }
    private static ResponseEntity<byte[]> download(XSSFWorkbook book,String name)throws java.io.IOException{
        var out=new ByteArrayOutputStream();book.write(out);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")).header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\""+name+"\"").body(out.toByteArray());
    }
}
