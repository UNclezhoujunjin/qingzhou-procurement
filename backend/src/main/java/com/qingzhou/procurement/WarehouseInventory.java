package com.qingzhou.procurement;

import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

final class WarehouseInventory {
    final JdbcTemplate db;
    WarehouseInventory(JdbcTemplate db){this.db=db;}
    static long location(Long id){return id==null?1:id;}
    void requireWarehouse(long id){if(db.queryForObject("SELECT COUNT(*) FROM warehouse WHERE id=?",Integer.class,id)!=1)throw new BusinessError(404,"仓库不存在");}
    int balance(long product,long warehouse){
        requireWarehouse(warehouse);
        var rows=db.queryForList("SELECT quantity FROM warehouse_stock WHERE product_id=? AND warehouse_id=?",Integer.class,product,warehouse);
        if(!rows.isEmpty())return rows.get(0);
        return warehouse==1&&db.queryForObject("SELECT COUNT(*) FROM warehouse_stock WHERE product_id=?",Integer.class,product)==0?
            db.queryForObject("SELECT stock FROM product WHERE id=?",Integer.class,product):0;
    }
    // All stock writers hold the same product row lock before changing a warehouse.
    int change(Map<String,Object> p,long warehouse,int delta){
        long product=((Number)p.get("id")).longValue();requireWarehouse(warehouse);
        if(db.queryForObject("SELECT COUNT(*) FROM warehouse_stock WHERE product_id=?",Integer.class,product)==0)
            db.update("INSERT INTO warehouse_stock(warehouse_id,product_id,quantity) VALUES (1,?,?)",product,p.get("stock"));
        if(db.queryForObject("SELECT COUNT(*) FROM warehouse_stock WHERE product_id=? AND warehouse_id=?",Integer.class,product,warehouse)==0)
            db.update("INSERT INTO warehouse_stock(warehouse_id,product_id,quantity) VALUES (?,?,0)",warehouse,product);
        if(db.update("UPDATE warehouse_stock SET quantity=quantity+? WHERE product_id=? AND warehouse_id=? AND quantity+?>=0",delta,product,warehouse,delta)!=1)
            throw new BusinessError(409,"所选仓库库存不足，请刷新或先调拨");
        return balance(product,warehouse);
    }
    List<Map<String,Object>> snapshot(long warehouse){
        requireWarehouse(warehouse);
        return db.queryForList("""
            SELECT p.*,s.name AS supplier_name,COALESCE(ws.quantity,CASE WHEN ?=1 AND NOT EXISTS(SELECT 1 FROM warehouse_stock z WHERE z.product_id=p.id) THEN p.stock ELSE 0 END) AS warehouse_quantity
            FROM product p JOIN supplier s ON s.id=p.supplier_id LEFT JOIN warehouse_stock ws ON ws.product_id=p.id AND ws.warehouse_id=? ORDER BY p.id
            """,warehouse,warehouse);
    }
}

@RestController @RequestMapping("/api/warehouses")
class WarehouseController {
    private final Writes writes;private final Accounts accounts;
    WarehouseController(Writes writes,Accounts accounts){this.writes=writes;this.accounts=accounts;}
    @GetMapping List<Map<String,Object>> list(Authentication auth){accounts.current(auth);return writes.db.queryForList("SELECT * FROM warehouse ORDER BY id");}
    record Create(@NotBlank @Size(max=40) String code,@NotBlank @Size(max=100) String name){}
    @PostMapping @Transactional Map<String,String> create(Authentication auth,@Valid @RequestBody Create in,@RequestHeader("Idempotency-Key") String key){
        var a=accounts.current(auth);a.require("ADMIN");if(writes.claim(a,"CREATE_WAREHOUSE",key,in.toString(),in.code())!=null)return Map.of("message","仓库已创建");
        writes.db.update("INSERT INTO warehouse(code,name) VALUES (?,?)",in.code().strip(),in.name().strip());writes.audit(a,"新增仓库",in.code(),in.name());return Map.of("message","仓库已创建");
    }
    @GetMapping("/{id}/stock") List<Map<String,Object>> stock(Authentication auth,@PathVariable long id){
        accounts.current(auth);return new WarehouseInventory(writes.db).snapshot(id);
    }
    record Transfer(@Positive long productId,@Positive long fromWarehouseId,@Positive long toWarehouseId,@Min(1) @Max(100000) int quantity,@NotBlank @Size(max=300) String reason){}
    @PostMapping("/transfers") @Transactional Map<String,Object> transfer(Authentication auth,@Valid @RequestBody Transfer in,@RequestHeader("Idempotency-Key") String key){
        var a=accounts.current(auth);a.require("ADMIN","WAREHOUSE");if(in.fromWarehouseId()==in.toWarehouseId())throw new BusinessError(400,"调出仓库和调入仓库不能相同");
        String id=UUID.randomUUID().toString();String existing=writes.claim(a,"WAREHOUSE_TRANSFER",key,in.toString(),id);
        if(existing!=null)return writes.one("SELECT * FROM warehouse_transfer WHERE id=?",existing);
        var p=writes.one("SELECT * FROM product WHERE id=? FOR UPDATE",in.productId());
        var w=new WarehouseInventory(writes.db);int out=w.change(p,in.fromWarehouseId(),-in.quantity());int into=w.change(p,in.toWarehouseId(),in.quantity());
        writes.db.update("UPDATE product SET stock_version=stock_version+1 WHERE id=?",in.productId());
        writes.db.update("INSERT INTO warehouse_transfer(id,product_id,from_warehouse_id,to_warehouse_id,quantity,reason,actor_id) VALUES (?,?,?,?,?,?,?)",id,in.productId(),in.fromWarehouseId(),in.toWarehouseId(),in.quantity(),in.reason().strip(),a.id());
        for(var side:List.of(Map.entry(in.fromWarehouseId(),-in.quantity()),Map.entry(in.toWarehouseId(),in.quantity())))
            writes.db.update("INSERT INTO stock_movement(id,product_id,type,quantity,balance,reference,operator_id,business_type,warehouse_id,warehouse_balance) VALUES (?,?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(),in.productId(),side.getValue()<0?"OUT":"IN",side.getValue(),p.get("stock"),id,a.id(),side.getValue()<0?"TRANSFER_OUT":"TRANSFER_IN",side.getKey(),side.getValue()<0?out:into);
        writes.audit(a,"仓库调拨",id,in.reason());return writes.one("SELECT * FROM warehouse_transfer WHERE id=?",id);
    }
    @GetMapping("/transfers") List<Map<String,Object>> transfers(Authentication auth){
        accounts.current(auth).require("ADMIN","WAREHOUSE","BUYER");
        return writes.db.queryForList("SELECT t.*,p.name AS product_name,f.name AS from_name,w.name AS to_name,u.display_name AS actor_name FROM warehouse_transfer t JOIN product p ON p.id=t.product_id JOIN warehouse f ON f.id=t.from_warehouse_id JOIN warehouse w ON w.id=t.to_warehouse_id JOIN app_user u ON u.id=t.actor_id ORDER BY t.created_at DESC,t.id DESC LIMIT 100");
    }
}
