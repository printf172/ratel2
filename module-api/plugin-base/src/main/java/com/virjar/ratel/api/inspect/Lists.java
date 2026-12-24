package com.virjar.ratel.api.inspect;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.concurrent.CopyOnWriteArrayList;

/** 1.x api.inspect.Lists 的最小子集（SuperAppium 用）。 */
public final class Lists {

    private Lists() {
    }

    public static <E> ArrayList<E> newArrayList() {
        return new ArrayList<>();
    }

    @SafeVarargs
    public static <E> ArrayList<E> newArrayList(E... elements) {
        ArrayList<E> list = new ArrayList<>();
        if (elements != null) {
            for (E e : elements) {
                list.add(e);
            }
        }
        return list;
    }

    public static <E> ArrayList<E> newArrayList(Iterable<? extends E> elements) {
        ArrayList<E> list = new ArrayList<>();
        if (elements != null) {
            for (E e : elements) {
                list.add(e);
            }
        }
        return list;
    }

    public static <E> CopyOnWriteArrayList<E> newCopyOnWriteArrayList() {
        return new CopyOnWriteArrayList<>();
    }

    @SafeVarargs
    public static <E> CopyOnWriteArrayList<E> newCopyOnWriteArrayList(E... elements) {
        CopyOnWriteArrayList<E> list = new CopyOnWriteArrayList<>();
        if (elements != null) {
            for (E e : elements) {
                list.add(e);
            }
        }
        return list;
    }

    public static <E> CopyOnWriteArrayList<E> newCopyOnWriteArrayList(
            Iterable<? extends E> elements) {
        CopyOnWriteArrayList<E> list = new CopyOnWriteArrayList<>();
        if (elements != null) {
            for (E e : elements) {
                list.add(e);
            }
        }
        return list;
    }

    public static <E> LinkedList<E> newLinkedList() {
        return new LinkedList<>();
    }
}
