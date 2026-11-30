CREATE TABLE procurement_budget_policy (
 id INTEGER PRIMARY KEY CHECK (id=1),
 employee_cap DECIMAL(14,2) NOT NULL CHECK (employee_cap>0),
 manager_cap DECIMAL(14,2) NOT NULL CHECK (manager_cap>0),
 admin_cap DECIMAL(14,2) NOT NULL CHECK (admin_cap>0),
 admin_threshold DECIMAL(14,2) NOT NULL CHECK (admin_threshold>0),
 version INTEGER NOT NULL DEFAULT 0
);
INSERT INTO procurement_budget_policy(id,employee_cap,manager_cap,admin_cap,admin_threshold)
 VALUES (1,50000,100000,500000,20000);
ALTER TABLE purchase_request ADD COLUMN requires_admin_approval BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE purchase_request ADD COLUMN planning_days INTEGER CHECK (planning_days IN (7,15,30));
