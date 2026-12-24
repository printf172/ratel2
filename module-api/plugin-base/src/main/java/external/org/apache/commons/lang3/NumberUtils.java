package external.org.apache.commons.lang3;

/** 精简 commons-lang3 NumberUtils（SuperAppium 用到的 toInt/toDouble）。 */
public final class NumberUtils {

    private NumberUtils() {
    }

    public static int toInt(String str) {
        return toInt(str, 0);
    }

    public static int toInt(String str, int defaultValue) {
        if (str == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(str.trim());
        } catch (Throwable t) {
            return defaultValue;
        }
    }

    public static double toDouble(String str) {
        return toDouble(str, 0.0d);
    }

    public static double toDouble(String str, double defaultValue) {
        if (str == null) {
            return defaultValue;
        }
        try {
            return Double.parseDouble(str.trim());
        } catch (Throwable t) {
            return defaultValue;
        }
    }
}
