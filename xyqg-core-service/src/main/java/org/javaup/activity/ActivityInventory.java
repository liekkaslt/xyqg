package org.javaup.activity;

/** An observation only; reads never initialize or restore reservation stock. */
public record ActivityInventory(long voucherId,Integer stock,boolean available) {
    public static ActivityInventory unavailable(long id){return new ActivityInventory(id,null,false);}
}
