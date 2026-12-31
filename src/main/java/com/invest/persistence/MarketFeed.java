package com.invest.persistence;

import java.math.BigDecimal;

/** 数据商适配边界。仅提供市场及代码，时间均为 UTC 秒，汇率为每单位原币对应人民币。 */
@FunctionalInterface
public interface MarketFeed {
    Snapshot fetch(String market, String code, long now);

    /** 自动刷新须由适配器显式声明已授权，默认不允许产生调用费用。 */
    default boolean automatic() { return false; }

    record Snapshot(String source, long observed, long fetched, String currency, BigDecimal price,
                    BigDecimal rate, Long rateAt, String title, String url, long published) {}
}
