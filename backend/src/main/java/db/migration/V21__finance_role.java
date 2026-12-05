package db.migration;

import java.util.ArrayList;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Replace only the original role check; preserve all existing accounts and foreign keys. */
public class V21__finance_role extends BaseJavaMigration {
    @Override public void migrate(Context context) throws Exception {
        var connection=context.getConnection();var names=new ArrayList<String>();
        try(var query=connection.prepareStatement("""
            SELECT tc.constraint_name FROM information_schema.table_constraints tc
            JOIN information_schema.check_constraints cc ON cc.constraint_catalog=tc.constraint_catalog
              AND cc.constraint_schema=tc.constraint_schema AND cc.constraint_name=tc.constraint_name
            WHERE tc.table_name='app_user' AND tc.constraint_schema=CURRENT_SCHEMA
            AND tc.constraint_type='CHECK' AND LOWER(cc.check_clause) LIKE '%role%' AND LOWER(cc.check_clause) LIKE '%warehouse%'
            """);var rows=query.executeQuery()){
            while(rows.next())names.add(rows.getString(1));
        }
        if(names.size()!=1)throw new IllegalStateException("Expected exactly one existing account role constraint");
        try(var statement=connection.createStatement()){
            statement.execute("ALTER TABLE app_user DROP CONSTRAINT \""+names.get(0).replace("\"","\"\"")+"\"");
            statement.execute("ALTER TABLE app_user ADD CONSTRAINT ck_app_user_role CHECK (role IN ('ADMIN','EMPLOYEE','MANAGER','BUYER','WAREHOUSE','FINANCE'))");
        }
    }
}
