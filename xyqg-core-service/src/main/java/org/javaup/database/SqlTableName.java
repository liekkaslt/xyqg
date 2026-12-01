package org.javaup.database;

import java.util.Set;

/** The only identifiers interpolated by bootstrap XML. Values use #{} parameters everywhere else. */
public final class SqlTableName {
    private static final Set<String> FIXED=Set.of("tb_voucher_order","tb_voucher_order_legacy","tb_voucher_order_template",
            "tb_user_order_index_0","tb_user_order_index_1");
    private final String name;
    public SqlTableName(String name) {
        if(name==null || (!FIXED.contains(name) && !name.matches("tb_voucher_order_\\d{4}(0[1-9]|1[0-2])")))
            throw new IllegalArgumentException("非法物理表名: "+name);
        this.name=name;
    }
    public String getName() { return name; }
}
