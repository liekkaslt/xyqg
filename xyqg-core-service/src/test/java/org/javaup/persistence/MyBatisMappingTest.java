package org.javaup.persistence;

import org.h2.jdbcx.JdbcDataSource;
import org.javaup.database.SqlTableName;
import org.javaup.mapper.CoreActivityMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MyBatisMappingTest {
    @Test void activityStatementsKeepTheirTwoSecondTimeout() {
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:mp_mapping;MODE=MySQL");
        var configuration=MyBatisTestSupport.sessions(ds).getConfiguration();
        for(String method:new String[]{"findDetail","inventory","ids","addTask","tasks","complete","retry",
                "insertVoucher","insertSeckill","lockVersion","editVoucher","incrementVersion"}) {
            assertEquals(2,configuration.getMappedStatement(CoreActivityMapper.class.getName()+"."+method).getTimeout());
        }
    }
    @Test void physicalIdentifiersOnlyAllowKnownOrderTablesAndValidMonths() {
        assertEquals("tb_voucher_order_202611",new SqlTableName("tb_voucher_order_202611").getName());
        assertThrows(IllegalArgumentException.class,()->new SqlTableName("tb_voucher_order_202613"));
        assertThrows(IllegalArgumentException.class,()->new SqlTableName("tb_voucher_order_202611; DROP TABLE tb_user"));
        assertThrows(IllegalArgumentException.class,()->new SqlTableName("tb_user_order_index_2"));
    }
}
