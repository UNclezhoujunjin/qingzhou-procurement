package com.qingzhou.procurement;

import java.io.*;
import java.math.BigDecimal;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import jakarta.validation.Validator;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController @RequestMapping("/api/excel")
class ExcelController {
    static {ZipSecureFile.setMaxEntrySize(8L*1024*1024);ZipSecureFile.setMaxTextSize(8L*1024*1024);}
    private static final List<String> PRODUCTS=List.of("SKU","商品名称","分类","单位","单价","安全库存","供应商ID");
    private static final List<String> SUPPLIERS=List.of("供应商名称","联系人","联系电话","交货周期");
    private final Accounts accounts;private final Writes writes;private final ProcurementService service;private final ProductImportController productImport;private final BrowseController browse;private final Validator validator;
    ExcelController(Accounts accounts,Writes writes,ProcurementService service,ProductImportController productImport,BrowseController browse,Validator validator){this.accounts=accounts;this.writes=writes;this.service=service;this.productImport=productImport;this.browse=browse;this.validator=validator;}
    @GetMapping("/template/{kind}") ResponseEntity<byte[]> template(Authentication auth,@PathVariable String kind){
        accounts.current(auth).require("ADMIN","BUYER");
        return workbook(kind,List.of(headers(kind)),new ArrayList<>());
    }
    private List<String> headers(String kind){return switch(kind){case "products"->PRODUCTS;case "suppliers"->SUPPLIERS;default->throw new BusinessError(400,"不支持的Excel导入类型");};}
    @PostMapping("/{kind}/preview") Map<String,Object> preview(Authentication auth,@PathVariable String kind,@RequestParam MultipartFile file){
        accounts.current(auth).require("ADMIN","BUYER");
        var header=headers(kind);
        if(file.isEmpty()||file.getSize()>240*1024||!Objects.toString(file.getOriginalFilename(),"").toLowerCase(Locale.ROOT).endsWith(".xlsx"))throw new BusinessError(400,"请上传不超过240KB的.xlsx工作簿");
        var rows=new ArrayList<List<String>>();
        try(var wb=new XSSFWorkbook(file.getInputStream())){
            if(wb.getNumberOfSheets()!=1)throw new BusinessError(400,"仅允许一个工作表");
            var sheet=wb.getSheetAt(0);
            if(sheet.getLastRowNum()>200)throw new BusinessError(400,"每批最多200行");
            var first=sheet.getRow(0);
            if(first==null||!row(first,header.size()).equals(header))throw new BusinessError(400,"Excel表头不正确，请使用下载模板");
            for(int i=1;i<=sheet.getLastRowNum();i++){var r=sheet.getRow(i);if(r==null)throw new BusinessError(400,"第 "+(i+1)+" 行为空，请删除空行");rows.add(row(r,header.size()));}
        }catch(BusinessError e){throw e;}catch(Exception e){throw new BusinessError(400,"无法读取Excel文件，请检查格式与内容");}
        if(rows.isEmpty())throw new BusinessError(400,"没有可导入的数据");
        if(kind.equals("products")){
            var parsed=new ArrayList<ApiController.ProductInput>();
            for(int i=0;i<rows.size();i++){var r=rows.get(i);try{parsed.add(new ApiController.ProductInput(r.get(0),r.get(1),r.get(2),r.get(3),new BigDecimal(r.get(4)),Integer.parseInt(r.get(5)),Long.parseLong(r.get(6))));}catch(NumberFormatException e){throw new BusinessError(400,"第 "+(i+2)+" 行数字格式错误");}}
            var result=new LinkedHashMap<>(productImport.preview(auth,new ProductImportController.Batch(parsed)));result.put("rows",parsed);return result;
        }
        var parsed=new ArrayList<ApiController.SupplierInput>();
        for(int i=0;i<rows.size();i++){var r=rows.get(i);try{parsed.add(new ApiController.SupplierInput(r.get(0),r.get(1),r.get(2),r.get(3).isBlank()?null:Integer.valueOf(r.get(3))));}catch(NumberFormatException e){throw new BusinessError(400,"第 "+(i+2)+" 行交货周期格式错误");}}
        var result=new LinkedHashMap<>(checkSuppliers(parsed));result.put("rows",parsed);return result;
    }
    private static List<String> row(Row row,int columns){
        if(row.getLastCellNum()>columns)throw new BusinessError(400,"Excel存在额外列");
        var result=new ArrayList<String>();
        for(int i=0;i<columns;i++){
            var c=row.getCell(i);String text="";
            if(c!=null)text=switch(c.getCellType()){
                case STRING->c.getStringCellValue();
                case NUMERIC->BigDecimal.valueOf(c.getNumericCellValue()).stripTrailingZeros().toPlainString();
                case BLANK->"";
                default->throw new BusinessError(400,"不允许公式、布尔值或错误单元格，请使用纯文本和数字");
            };
            if(text.length()>300)throw new BusinessError(400,"Excel单元格内容过长");
            result.add(text.strip());
        }return result;
    }
    record Suppliers(List<ApiController.SupplierInput> rows){}
    private Map<String,Object> checkSuppliers(List<ApiController.SupplierInput> rows){
        if(rows==null||rows.isEmpty()||rows.size()>200)throw new BusinessError(400,"每批1至200行");
        var seen=new HashSet<String>();var errors=new ArrayList<Map<String,Object>>();
        for(int i=0;i<rows.size();i++){var r=rows.get(i);var messages=new ArrayList<String>();if(r==null)messages.add("供应商行不能为空");else{
            validator.validate(r).forEach(v->messages.add(v.getPropertyPath()+": "+v.getMessage()));
            if(r.name()!=null){String name=r.name().strip();if(!seen.add(name.toLowerCase(Locale.ROOT)))messages.add("文件内名称重复");if(writes.db.queryForObject("SELECT COUNT(*) FROM supplier WHERE LOWER(name)=LOWER(?)",Integer.class,name)>0)messages.add("供应商已存在");}
        }if(!messages.isEmpty())errors.add(Map.of("row",i+2,"messages",messages));}
        return Map.of("valid",errors.isEmpty(),"total",rows.size(),"errors",errors);
    }
    @PostMapping("/suppliers/import") @Transactional Map<String,Object> suppliers(Authentication auth,@RequestBody Suppliers batch,@RequestHeader("Idempotency-Key") String key){
        var a=accounts.current(auth);a.require("ADMIN","BUYER");
        if(batch==null||batch.rows()==null||batch.rows().isEmpty()||batch.rows().size()>200)throw new BusinessError(400,"每批1至200行");
        if(writes.claim(a,"IMPORT_SUPPLIERS",key,batch.toString(),key)!=null)return Map.of("imported",batch.rows().size());
        // Serialize supplier batch checks so concurrent imports cannot duplicate names.
        writes.one("SELECT id FROM administration_lock WHERE id=1 FOR UPDATE");
        if(!Boolean.TRUE.equals(checkSuppliers(batch.rows()).get("valid")))throw new BusinessError(400,"供应商预检查未通过，请重新校验");
        for(var item:batch.rows())service.supplier(a,item);
        return Map.of("imported",batch.rows().size());
    }
    @GetMapping("/report/{kind}") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    ResponseEntity<byte[]> report(Authentication auth,@PathVariable String kind,@RequestParam(defaultValue="") String q,@RequestParam(required=false) Long warehouseId){
        var a=accounts.current(auth);
        if(q.length()>120)throw new BusinessError(400,"搜索词过长");
        List<String> keys,headers;
        List<Map<String,Object>> records=new ArrayList<>();
        if(kind.equals("warehouse")){
            if(warehouseId!=null)new WarehouseInventory(writes.db).requireWarehouse(warehouseId);
            keys=List.of("warehouse","sku","name","unit","quantity");headers=List.of("仓库","SKU","商品","单位","分仓库存");
            for(var warehouse:writes.db.queryForList("SELECT * FROM warehouse ORDER BY id")){
                if(warehouseId!=null&&warehouseId.longValue()!=((Number)warehouse.get("id")).longValue())continue;
                for(var p:new WarehouseInventory(writes.db).snapshot(((Number)warehouse.get("id")).longValue())){
                    if(!q.isBlank()&&!List.of(p.get("sku"),p.get("name")).stream().anyMatch(v->v.toString().toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT))))continue;
                    var row=new LinkedHashMap<String,Object>(p);row.put("warehouse",warehouse.get("name"));row.put("quantity",p.get("warehouse_quantity"));records.add(row);
                    if(records.size()>5000)throw new BusinessError(400,"记录超过5000行，请缩小范围");
                }
            }
        }else{
            switch(kind){
                case "requests"->{keys=List.of("number","applicant_name","department","product_name","amount","status","created_at");headers=List.of("申请编号","申请人","部门","采购内容","金额","状态","提交时间");}
                case "orders"->{keys=List.of("number","supplier_name","product_name","amount","fulfillment_status","created_at");headers=List.of("订单编号","供应商","采购内容","金额","状态","下单时间");}
                case "products"->{keys=List.of("sku","name","category","unit","price","stock","min_stock","supplier_name");headers=List.of("SKU","商品","分类","单位","参考单价","总库存","安全库存","供应商");}
                case "movements"->{keys=List.of("product_name","business_type","quantity","balance","warehouse_name","warehouse_balance","reference","operator_name","created_at");headers=List.of("商品","业务类型","数量","总库存结存","仓库","分仓结存","来源","操作人","时间");}
                default->throw new BusinessError(400,"不支持的报表类型");
            }
            for(int page=1;page<=50;page++){
                var data=browse.browse(auth,kind,page,100,q,"ALL","ALL","ALL",false,"ALL",null,null,"");
                long total=((Number)data.get("total")).longValue();if(total>5000)throw new BusinessError(400,"记录超过5000行，请缩小范围");
                @SuppressWarnings("unchecked") var items=(List<Map<String,Object>>)data.get("items");records.addAll(items);
                if(records.size()>=total||items.isEmpty())break;
            }
        }
        var body=new ArrayList<List<Object>>();for(var record:records){var values=new ArrayList<Object>();for(String key:keys)values.add(record.get(key));body.add(values);}
        return workbook(kind,List.of(headers),body);
    }
    private static ResponseEntity<byte[]> workbook(String name,List<List<String>> headers,List<List<Object>> body){
        try(var wb=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=wb.createSheet("数据");
            int index=0;for(var row:headers){var r=sheet.createRow(index++);for(int j=0;j<row.size();j++)r.createCell(j).setCellValue(row.get(j));}
            for(var values:body){var r=sheet.createRow(index++);for(int j=0;j<values.size();j++){var val=values.get(j);var cell=r.createCell(j);if(val instanceof Number n)cell.setCellValue(n.doubleValue());else cell.setCellValue(Objects.toString(val,""));}}
            sheet.createFreezePane(0,1);for(int i=0;i<headers.get(0).size();i++)sheet.setColumnWidth(i,22*256);
            wb.write(out);
            return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\""+name+".xlsx\"").contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")).body(out.toByteArray());
        }catch(IOException e){throw new BusinessError(500,"Excel生成失败");}
    }
}
