package org.javaup.seckill;
import cn.hutool.core.util.StrUtil;
import org.javaup.exception.XyqgFrameException;
import org.javaup.model.SeckillVoucherFullModel;
import org.javaup.service.IUserInfoService;
import org.springframework.stereotype.Service;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Shared eligibility rules, independent of legacy Kafka order creation. */
@Service
public class SeckillEligibilityService {
    private final IUserInfoService users;
    public SeckillEligibilityService(IUserInfoService users){this.users=users;}
    public void verifyUserLevel(SeckillVoucherFullModel voucher,Long userId) {
        String raw=voucher.getAllowedLevels();Integer minimum=voucher.getMinLevel();
        if(StrUtil.isBlank(raw) && minimum==null)return;
        var user=users.getByUserId(userId);
        if(user==null)throw new UserIneligibleException("用户信息不存在");
        Integer level=user.getLevel();boolean allowed=true;
        if(StrUtil.isNotBlank(raw)) {
            Set<Integer> levels;
            try{levels=Arrays.stream(raw.split(",")).map(String::trim).filter(s->!s.isEmpty()).map(Integer::valueOf).collect(Collectors.toSet());}
            catch(NumberFormatException e){throw new XyqgFrameException("活动会员规则配置错误，请联系商家");}
            if(!levels.isEmpty())allowed=levels.contains(level);
        }
        if(minimum!=null)allowed=allowed && Objects.nonNull(level) && level>=minimum;
        if(!allowed)throw new UserIneligibleException("当前会员级别不满足参与条件");
    }
    public static class UserIneligibleException extends XyqgFrameException {
        public UserIneligibleException(String message) { super(message); }
    }
}
