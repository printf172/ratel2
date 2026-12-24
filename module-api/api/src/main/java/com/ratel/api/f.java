package com.ratel.api;

import java.lang.reflect.Method;

/**
 * hook 能力抽象（runtime 实现并经 h 桥注入）。语义：HookProvider。
 * a(Method, c)=hookMethod（失败返回 null），b(Method)=unhook，c(Method)=deoptimize。
 */
public interface f {

    /** 语义：hookMethod(target, handler)。 */
    c.e a(Method target, c handler);

    /** 语义：unhookMethod(target)。 */
    boolean b(Method target);

    /** 语义：deoptimize(method)。 */
    boolean c(Method method);

    /** 语义：invokeOriginalMethod(target, thisObject, args)——绕过 hook 调原方法。 */
    Object d(Method target, Object thisObject, Object[] args) throws Throwable;

    /** 语义：hookConstructor(constructor, handler)（LSPlant 支持构造器 hook）。 */
    c.e e(java.lang.reflect.Constructor<?> target, c handler);

    /** 语义：unhookConstructor(constructor)。 */
    boolean f(java.lang.reflect.Constructor<?> target);
}
