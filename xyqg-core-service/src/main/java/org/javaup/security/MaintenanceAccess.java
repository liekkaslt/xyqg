package org.javaup.security;

import org.javaup.activity.ActivityCacheProperties;
import org.javaup.utils.UserHolder;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Shop writes share the explicit activity-maintenance allowlist. */
@Component
public class MaintenanceAccess {
    private final ActivityCacheProperties properties;
    public MaintenanceAccess(ActivityCacheProperties properties) { this.properties = properties; }

    public long requireManager() {
        var user = UserHolder.getUser();
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        if (!properties.getManagerUserIds().contains(user.getId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前账号没有商铺维护权限");
        return user.getId();
    }
}
