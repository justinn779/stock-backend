package tw.justin.stockwash.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;

/** 檢查憑證與參數。參數都先收字串再檢查，錯誤格式才能統一，而且沒有憑證時一定先得到 401。 */
public final class ApiParams {

    private static final String BEARER = "Bearer ";

    private ApiParams() {
    }

    /** 沒有設定憑證，或憑證太短時一律拒絕。 */
    public static void requireToken(String authorization, String expected, int minLength) {
        String token = expected == null ? "" : expected.strip();
        String actual = authorization != null && authorization.startsWith(BEARER)
                ? authorization.substring(BEARER.length()).strip() : "";
        // 比對雜湊值，花費的時間不會透露內容或長度
        if (token.isEmpty() || token.length() < minLength || !MessageDigest.isEqual(sha256(token), sha256(actual))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "需要有效的憑證");
        }
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }

    /** 沒有給時回傳 null。 */
    public static LocalDate date(String name, String text) {
        if (blankToNull(text) == null) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeException e) {
            throw ApiException.invalid(name + " 的格式必須是 YYYY-MM-DD");
        }
    }

    /** 沒有給時回傳 null。 */
    public static <E extends Enum<E>> E option(String name, String text, Class<E> type) {
        if (blankToNull(text) == null) {
            return null;
        }
        return Arrays.stream(type.getEnumConstants()).filter(value -> value.name().equals(text)).findFirst()
                .orElseThrow(() -> ApiException.invalid(name + " 必須是 " + Arrays.stream(type.getEnumConstants())
                        .map(Enum::name).collect(Collectors.joining(" 或 "))));
    }

    public static int integer(String name, String text, int min, int max) {
        try {
            int value = Integer.parseInt(text);
            if (value >= min && value <= max) {
                return value;
            }
        } catch (NumberFormatException e) {
            // 和超出範圍回同一種錯誤
        }
        throw ApiException.invalid(
                name + (max == Integer.MAX_VALUE ? " 必須是 " + min + " 以上的整數" : " 必須是 " + min + "～" + max + " 的整數"));
    }

    public static long id(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw ApiException.invalid("id 必須是數字");
        }
    }
}
