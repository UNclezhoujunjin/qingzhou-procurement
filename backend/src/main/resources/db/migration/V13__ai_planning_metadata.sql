ALTER TABLE supplier ADD COLUMN lead_time_days INTEGER CHECK (lead_time_days BETWEEN 0 AND 365);
ALTER TABLE purchase_request ADD COLUMN budget DECIMAL(14,2) CHECK (budget > 0);
