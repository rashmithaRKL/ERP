package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Upgrade a populated V101 shop through V105. Earlier receipts have no known original print outcome. */
class PosReceiptRecoveryMigrationTest extends IntegrationTestBase {
    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void earlierReceiptsRemainCopiesOnlyWithTheirPostedValuesAndHistoryIntact() {
        String schema = "pos_v103_" + id().replace("-", "");
        try {
            flyway(schema, "101").migrate();
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                update("SET LOCAL search_path TO " + schema);
                s.db().execute(LEGACY);
            });
            String sales = schema + ".pos_sales";
            var before = row("SELECT to_jsonb(p)::text AS original FROM " + sales + " p");
            var snapshot = row("SELECT * FROM " + schema + ".document_snapshots WHERE document_id='sale'");

            var upgraded = flyway(schema, "105");
            upgraded.migrate();
            upgraded.validate();
            assertThat(upgraded.info().current().getVersion().getVersion()).isEqualTo("105");
            assertThat(row("SELECT (to_jsonb(p)-ARRAY['receipt_status','print_attempts','receipt_resolved_at',"
                            + "'receipt_resolved_by'])::text AS original FROM " + sales + " p"))
                    .isEqualTo(before);
            assertThat(row("SELECT * FROM " + schema + ".document_snapshots WHERE document_id='sale'"))
                    .isEqualTo(snapshot);
            assertThat(row("SELECT * FROM " + sales))
                    .containsEntry("receipt_status", null)
                    .containsEntry("print_attempts", 0)
                    .containsEntry("receipt_resolved_at", null)
                    .containsEntry("receipt_resolved_by", null);
            assertThatThrownBy(() -> update("UPDATE " + sales + " SET receipt_status='PENDING'"))
                    .hasMessageContaining("keeps its print status");
            assertThatThrownBy(() -> update("UPDATE " + sales + " SET print_attempts=1"))
                    .hasMessageContaining("counts print attempts upward");
            assertThatThrownBy(() -> update("INSERT INTO " + sales + " SELECT * FROM " + sales))
                    .hasMessageContaining("must start pending");
            update("UPDATE " + sales + " SET print_count=print_count+1");
            assertThat(count("SELECT print_count FROM " + sales)).isEqualTo(4);
        } finally {
            update("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    private Flyway flyway(String schema, String target) {
        return Flyway.configure()
                .dataSource(s.db().getDataSource())
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    private static final String LEGACY = """
            INSERT INTO tenants(id,name) VALUES('shop','Legacy shop');
            INSERT INTO users(id,tenant_id,email,name,password_hash,role)
                VALUES('cashier','shop','cashier@legacy.test','Cashier','unused','CASHIER');
            INSERT INTO factories(id,tenant_id,name,location) VALUES('f','shop','Shop','Here');
            INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES('w','shop','f','Stock','FINISHED');
            INSERT INTO pos_registers(id,tenant_id,code,name,warehouse_id,receipt_prefix,created_by,updated_by,last_receipt_no)
                VALUES('r','shop','TILL','Till','w','TL','cashier','cashier',1);
            INSERT INTO pos_sessions(id,tenant_id,number,register_id,cashier_id,business_date,opening_float)
                VALUES('session','shop','TILL-S00001','r','cashier',current_date,0);
            INSERT INTO journal_entries(id,tenant_id,reference,description,actor)
                VALUES('entry','shop','TL-00001','Till sale','Cashier');
            INSERT INTO journal_lines(id,tenant_id,entry_id,account,debit,credit)
                VALUES('d','shop','entry','POS_CASH',30,0),('c','shop','entry','SALES_REVENUE',0,30);
            INSERT INTO pos_sales(id,tenant_id,register_id,session_id,receipt_no,number,business_date,customer_name,
                prices_include_tax,line_count,subtotal,discount_total,net_amount,tax_amount,total_amount,tendered_amount,
                change_amount,cost_amount,entry_id,cashier_id,print_count)
                VALUES('sale','shop','r','session',1,'TL-00001',current_date,'Walk-in',true,1,30,0,30,0,30,50,20,0,'entry','cashier',3);
            INSERT INTO pos_sale_lines(id,tenant_id,sale_id,line_no,kind,charge_code,description,unit,factor,quantity,
                base_quantity,list_price,unit_price,amount,net_amount,tax_amount,gross_amount,income_account)
                VALUES('l','shop','sale',1,'CHARGE','DELIVERY','Delivery','pcs',1,1,1,30,30,30,30,0,30,'SALES_REVENUE');
            INSERT INTO pos_payment_methods(id,tenant_id,code,name,type,account,created_by,updated_by)
                VALUES('cash','shop','CASH','Cash','CASH','POS_CASH','cashier','cashier');
            INSERT INTO pos_sale_tenders(id,tenant_id,sale_id,line_no,method_id,type,account,amount,tendered)
                VALUES('payment','shop','sale',1,'cash','CASH','POS_CASH',30,50);
            """;
}
