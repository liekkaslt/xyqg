package org.javaup.reconciliation;

/** Evidence is contradictory or incomplete: never guess an inventory adjustment. */
public class ReconciliationConflict extends RuntimeException {
    public ReconciliationConflict(String message) { super(message); }
}
