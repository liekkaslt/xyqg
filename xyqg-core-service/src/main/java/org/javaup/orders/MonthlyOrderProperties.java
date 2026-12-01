package org.javaup.orders;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("orders.monthly")
public class MonthlyOrderProperties {
    private String schema = "xyqg_core";
    private int precreateMonths = 1;
    private boolean sqlShow;
    private String schemaMode="prepare";
    public String getSchemaMode() { return schemaMode; }
    public void setSchemaMode(String value) {
        if(!"prepare".equals(value) && !"validate".equals(value)) throw new IllegalArgumentException("schema-mode 仅支持 prepare 或 validate");
        schemaMode=value;
    }
    public String getSchema() { return schema; }
    public void setSchema(String schema) { this.schema = schema; }
    public int getPrecreateMonths() { return precreateMonths; }
    public void setPrecreateMonths(int value) {
        if (value < 1 || value > 12) throw new IllegalArgumentException("预建月表数量必须为 1～12");
        precreateMonths = value;
    }
    public boolean isSqlShow() { return sqlShow; }
    public void setSqlShow(boolean value) { sqlShow = value; }
}
