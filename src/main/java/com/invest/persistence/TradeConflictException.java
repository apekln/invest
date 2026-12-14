package com.invest.persistence;

/** 版本冲突，调用方需要重新读取最新成交后再处理。 */
public final class TradeConflictException extends RuntimeException {
    public TradeConflictException() {
        super("trade has changed; reload before retrying");
    }
}
