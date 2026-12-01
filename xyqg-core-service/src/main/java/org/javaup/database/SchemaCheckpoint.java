package org.javaup.database;

import lombok.Data;
@Data
public class SchemaCheckpoint {
    private long id;
    private long lastOrderId;
    private long copiedRows;
    private String status;
}
