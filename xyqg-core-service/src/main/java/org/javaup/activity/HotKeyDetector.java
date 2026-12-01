package org.javaup.activity;
/** Reporting must be bounded and nonblocking; losing hotness affects performance only. */
public interface HotKeyDetector {
    boolean recordAndIsHot(long voucherId);
    boolean isHot(long voucherId);
}
