package org.javaup.activity;
import org.javaup.exception.XyqgFrameException;
public class ActivityQueryException extends XyqgFrameException {
    public ActivityQueryException(String message) { super(message); }
    public static ActivityQueryException busy() { return new ActivityQueryException("活动查询繁忙，请稍后重试"); }
    public static ActivityQueryException missing() { return new ActivityQueryException("活动不存在"); }
}
