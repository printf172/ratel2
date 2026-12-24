package com.virjar.ratel.api.rposed.callbacks;

/** Rposed 兼容层：反注册句柄接口（对齐 1.x IRUnhook）。 */
public interface IRUnhook<T> {

    T getCallback();

    void unhook();
}
