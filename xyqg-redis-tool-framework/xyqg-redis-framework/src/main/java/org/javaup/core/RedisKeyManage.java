package org.javaup.core;


import lombok.Getter;

/**
 * @description: redis key管理
 * @author: 阿星不是程序员
 **/
@Getter
public enum RedisKeyManage {
    /**
     * Legacy support keys still used by login, membership, shop caching and access tokens.
     * */
    USER_INFO_KEY("user:info:%s","用户id","value为UserInfo类型","k"),

    CACHE_SHOP_KEY("cache:shop:%s","商铺id","value为Shop类型","k"),

    CACHE_SHOP_KEY_NULL("cache:shop_null:%s","商铺id","value为这是空值","k"),

    SECKILL_LIMIT_IP_SW_TAG_KEY("seckill:limit:ip:sw:{%s}:%s","秒杀券id（同槽位HashTag）","value为按IP的滑动窗口计数","k"),

    SECKILL_LIMIT_USER_SW_TAG_KEY("seckill:limit:user:sw:{%s}:%s","秒杀券id（同槽位HashTag）","value为按用户的滑动窗口计数","k"),

    SECKILL_LIMIT_IP_TB_TAG_KEY("seckill:limit:ip:tb:{%s}:%s","秒杀券id（同槽位HashTag）","value为按IP的令牌桶HASH（tokens/last_ms）","k"),

    SECKILL_LIMIT_USER_TB_TAG_KEY("seckill:limit:user:tb:{%s}:%s","秒杀券id（同槽位HashTag）","value为按用户的令牌桶HASH（tokens/last_ms）","k"),

    SECKILL_BLOCK_IP_TAG_KEY("seckill:block:ip:{%s}:%s","秒杀券id（同槽位HashTag）","value为按IP的临时封禁标记","k"),

    SECKILL_BLOCK_USER_TAG_KEY("seckill:block:user:{%s}:%s","秒杀券id（同槽位HashTag）","value为按用户的临时封禁标记","k"),

    SECKILL_VIOLATION_IP_TAG_KEY("seckill:violation:ip:{%s}:%s","秒杀券id（同槽位HashTag）","value为按IP的违规计数","k"),

    SECKILL_VIOLATION_USER_TAG_KEY("seckill:violation:user:{%s}:%s","秒杀券id（同槽位HashTag）","value为按用户的违规计数","k"),

    SECKILL_ACCESS_TOKEN_TAG_KEY("seckill:access:token:{%s}:%s","秒杀券id（同槽位HashTag）与用户id","访问令牌","k"),

    SECKILL_USER_LEVEL_MEMBERS_TAG_KEY("seckill:user:level:{%s}:members","用户等级（同槽位HashTag）","SET，member为用户id","k"),

    ;

    /**
     * key值
     * */
    private final String key;

    /**
     * key的说明
     * */
    private final String keyIntroduce;

    /**
     * value的说明
     * */
    private final String valueIntroduce;

    /**
     * 作者
     * */
    private final String author;

    RedisKeyManage(String key, String keyIntroduce, String valueIntroduce, String author){
        this.key = key;
        this.keyIntroduce = keyIntroduce;
        this.valueIntroduce = valueIntroduce;
        this.author = author;
    }

    public static RedisKeyManage getRc(String keyCode) {
        for (RedisKeyManage re : RedisKeyManage.values()) {
            if (re.key.equals(keyCode)) {
                return re;
            }
        }
        return null;
    }

}
