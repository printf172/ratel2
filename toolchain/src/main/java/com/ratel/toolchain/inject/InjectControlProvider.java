package com.ratel.toolchain.inject;

import org.jf.pxb.android.axml.AxmlVisitor;
import org.jf.pxb.android.axml.NodeVisitor;

/**
 * manifest 改写：向 application 注入控制 provider（群控 / 一机多号的对外控制通道）。
 *
 * <pre>
 * &lt;provider android:name="com.ratel.runtime.RatelControlProvider"
 *           android:authorities="&lt;pkg&gt;.ratel.control"
 *           android:exported="true" /&gt;
 * </pre>
 *
 * 已存在同 authority 的 provider 时不重复注入（幂等）。
 */
public class InjectControlProvider extends AxmlVisitor {

    public static final String PROVIDER_CLASS = "com.ratel.runtime.RatelControlProvider";
    /** 标记 meta-data：manager 扫描受管应用的依据。 */
    public static final String META_MANAGED = "com.ratel.managed";
    /** android.R.attr.exported */
    private static final int ATTR_EXPORTED = 0x01010010;
    /** android.R.attr.authorities */
    private static final int ATTR_AUTHORITIES = 0x01010018;

    private final String authority;

    public InjectControlProvider(AxmlVisitor av, String authority) {
        super(av);
        this.authority = authority;
    }

    @Override
    public NodeVisitor visitFirst(String namespace, String name) {
        return new NodeVisitor(super.visitFirst(namespace, name)) {
            @Override
            public NodeVisitor visitChild(String ns, String childName) {
                NodeVisitor original = super.visitChild(ns, childName);
                if (!"application".equals(childName)) {
                    return original;
                }
                return new ApplicationVisitor(original, authority);
            }
        };
    }

    private static final class ApplicationVisitor extends NodeVisitor {
        private final String authority;
        private boolean exists = false;
        private boolean metaExists = false;

        ApplicationVisitor(NodeVisitor nv, String authority) {
            super(nv);
            this.authority = authority;
        }

        @Override
        public NodeVisitor visitChild(String ns, String childName) {
            if ("provider".equals(childName)) {
                return new NodeVisitor(super.visitChild(ns, childName)) {
                    @Override
                    public void visitContentAttr(String ns2, String name2, int resourceId,
                                                 int type, Object obj) {
                        if ("authorities".equals(name2) && obj instanceof String
                                && ((String) obj).contains(authority)) {
                            exists = true;
                        }
                        super.visitContentAttr(ns2, name2, resourceId, type, obj);
                    }
                };
            }
            if ("meta-data".equals(childName)) {
                return new NodeVisitor(super.visitChild(ns, childName)) {
                    @Override
                    public void visitContentAttr(String ns2, String name2, int resourceId,
                                                 int type, Object obj) {
                        if ("name".equals(name2) && META_MANAGED.equals(obj)) {
                            metaExists = true;
                        }
                        super.visitContentAttr(ns2, name2, resourceId, type, obj);
                    }
                };
            }
            return super.visitChild(ns, childName);
        }

        @Override
        public void visitEnd() {
            if (!exists) {
                NodeVisitor p = super.visitChild(null, "provider");
                p.visitContentAttr(AxmlVisitor.NS_ANDROID, "name", AxmlVisitor.NAME_RESOURCE_ID,
                        AxmlVisitor.TYPE_STRING, PROVIDER_CLASS);
                p.visitContentAttr(AxmlVisitor.NS_ANDROID, "authorities", ATTR_AUTHORITIES,
                        AxmlVisitor.TYPE_STRING, authority);
                p.visitContentAttr(AxmlVisitor.NS_ANDROID, "exported", ATTR_EXPORTED,
                        AxmlVisitor.TYPE_INT_BOOLEAN, Boolean.TRUE);
            }
            if (!metaExists) {
                NodeVisitor m = super.visitChild(null, "meta-data");
                m.visitContentAttr(AxmlVisitor.NS_ANDROID, "name", AxmlVisitor.NAME_RESOURCE_ID,
                        AxmlVisitor.TYPE_STRING, META_MANAGED);
                m.visitContentAttr(AxmlVisitor.NS_ANDROID, "value", AxmlVisitor.VALUE_RESOURCE_ID,
                        AxmlVisitor.TYPE_INT_BOOLEAN, Boolean.TRUE);
            }
            super.visitEnd();
        }
    }
}
