package com.dwarfdroid.xserver;

public interface XLock extends AutoCloseable {
    @Override
    void close();
}
