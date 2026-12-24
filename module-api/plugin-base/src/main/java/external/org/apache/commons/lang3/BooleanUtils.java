package external.org.apache.commons.lang3;

/** 精简 commons-lang3 BooleanUtils（SuperAppium 用到的 toBoolean/toBooleanObject）。 */
public final class BooleanUtils {

    private BooleanUtils() {
    }

    public static boolean toBoolean(String str) {
        return toBooleanObject(str) == Boolean.TRUE;
    }

    public static Boolean toBooleanObject(String str) {
        if (str == null) {
            return null;
        }
        String s = str.trim();
        if ("true".equalsIgnoreCase(s) || "on".equalsIgnoreCase(s) || "yes".equalsIgnoreCase(s)
                || "y".equalsIgnoreCase(s) || "1".equals(s)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(s) || "off".equalsIgnoreCase(s) || "no".equalsIgnoreCase(s)
                || "n".equalsIgnoreCase(s) || "0".equals(s)) {
            return Boolean.FALSE;
        }
        return null;
    }
}
