package com.qingzhou.procurement;

import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FinanceMigrationTest {
    @Test void migrationPreservesPreexistingAccountsAndFinanceDocuments() throws Exception {
        String url="jdbc:h2:mem:finance-upgrade-"+UUID.randomUUID()+";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url,"sa","").locations("classpath:db/migration").target("20").load().migrate();
        try(var c=DriverManager.getConnection(url,"sa","");var s=c.createStatement()){
            s.executeUpdate("INSERT INTO app_user(id,username,password_hash,display_name,department,role) VALUES(101,'oldbuyer','hash','旧采购','采购','BUYER')");
            s.executeUpdate("INSERT INTO supplier(id,name,contact,phone) VALUES(101,'旧供应商','联系人','')");
            s.executeUpdate("INSERT INTO product(id,sku,name,category,unit,price,min_stock,stock,supplier_id) VALUES(101,'OLD-1','旧商品','办公','件',10,1,2,101)");
            s.executeUpdate("INSERT INTO purchase_request(id,number,applicant_id,product_id,quantity,unit_price,reason,status) VALUES('old-request','OLD-PR',101,101,2,10,'历史申请','ORDERED')");
            s.executeUpdate("INSERT INTO purchase_order(id,number,request_id,supplier_id,status,buyer_id) VALUES('old-order','OLD-PO','old-request',101,'OPEN',101)");
            s.executeUpdate("INSERT INTO request_line(id,request_id,product_id,supplier_id,product_name,sku,unit,quantity,unit_price) VALUES('old-req-line','old-request',101,101,'旧商品','OLD-1','件',2,10)");
            s.executeUpdate("INSERT INTO order_line(id,order_id,request_line_id,product_id,product_name,sku,unit,quantity,unit_price,received_quantity) VALUES('old-order-line','old-order','old-req-line',101,'旧商品','OLD-1','件',2,10,2)");
            s.executeUpdate("UPDATE purchase_order SET received_at=TIMESTAMP '2025-01-15 10:00:00' WHERE id='old-order'");
            s.executeUpdate("INSERT INTO finance_invoice(id,order_id,supplier_id,invoice_number,amount,invoice_date,actor_id) VALUES('old-invoice','old-order',101,'OLD-INV',20,CURRENT_DATE,101)");
            s.executeUpdate("INSERT INTO finance_payment(id,order_id,reference,amount,payment_date,actor_id) VALUES('old-payment','old-order','OLD-PAY',10,CURRENT_DATE,101)");
            s.executeUpdate("INSERT INTO finance_reconciliation(order_id,order_version,net_amount,note,actor_id) VALUES('old-order',0,20,'历史对账',101)");
        }
        Flyway.configure().dataSource(url,"sa","").locations("classpath:db/migration").load().migrate();
        try(var c=DriverManager.getConnection(url,"sa","");var s=c.createStatement()){
            try(var rs=s.executeQuery("SELECT role FROM app_user WHERE id=101")){assertTrue(rs.next());assertEquals("BUYER",rs.getString(1));}
            try(var rs=s.executeQuery("SELECT amount FROM finance_invoice WHERE id='old-invoice'")){assertTrue(rs.next());assertEquals(20,rs.getInt(1));}
            try(var rs=s.executeQuery("SELECT amount FROM finance_payment WHERE id='old-payment'")){assertTrue(rs.next());assertEquals(10,rs.getInt(1));}
            try(var rs=s.executeQuery("SELECT note,due_date FROM finance_reconciliation WHERE order_id='old-order'")){assertTrue(rs.next());assertEquals("历史对账",rs.getString(1));assertNull(rs.getDate(2));}
            try(var rs=s.executeQuery("SELECT quantity,receipt_date FROM finance_legacy_receipt_snapshot WHERE order_line_id='old-order-line'")){assertTrue(rs.next());assertEquals(2,rs.getInt(1));assertEquals("2025-01-15",rs.getDate(2).toString());}
            try(var rs=s.executeQuery("SELECT COUNT(*) FROM finance_payment_request")){assertTrue(rs.next());assertEquals(0,rs.getInt(1));}
            assertEquals(1,s.executeUpdate("INSERT INTO app_user(id,username,password_hash,display_name,department,role) VALUES(102,'newfinance','hash','财务','财务','FINANCE')"));
        }
    }
}
