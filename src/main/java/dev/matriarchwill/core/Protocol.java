package dev.matriarchwill.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.annotations.SerializedName;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Schema 1 bridge primitives. No string, number or boolean coercion at trust boundaries. */
public final class Protocol {
    public static final int SCHEMA = 1;
    public static final long FIXED_SCALE = 120_000L;
    public static final int MAX_JSON_BYTES = 65_536;
    public static final int MAX_DEPTH = 16;
    public static final Pattern ID_PATTERN = Pattern.compile("[a-zA-Z][a-zA-Z0-9_-]{0,31}");
    private static final Pattern DECIMAL = Pattern.compile("0|[1-9][0-9]{0,18}");
    private static final Pattern NUMBER = Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");

    private Protocol() {}

    /** The only codes allowed outside the server, including local document errors. */
    public enum PublicError {
        @SerializedName("invalid_request") INVALID_REQUEST,
        @SerializedName("capability_unavailable") CAPABILITY_UNAVAILABLE,
        @SerializedName("renderer_unavailable") RENDERER_UNAVAILABLE,
        @SerializedName("not_available") NOT_AVAILABLE,
        @SerializedName("stale_order") STALE_ORDER,
        @SerializedName("budget_limit") BUDGET_LIMIT,
        @SerializedName("protected_target") PROTECTED_TARGET,
        @SerializedName("heat_limit") HEAT_LIMIT,
        @SerializedName("pending_review") PENDING_REVIEW;

        public String code() { return name().toLowerCase(Locale.ROOT); }

        public static PublicError fromCode(String code) {
            for (var error : values()) if (error.code().equals(code)) return error;
            throw invalid();
        }
    }

    /** Never forward an exception stack or a diagnostic containing untrusted data. */
    public static final class ProtocolException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        private final PublicError error;

        public ProtocolException(PublicError error) {
            super(Objects.requireNonNull(error).code());
            this.error = error;
        }

        public PublicError error() { return error; }
    }

    public static ProtocolException invalid() { return new ProtocolException(PublicError.INVALID_REQUEST); }

    public static void require(boolean condition) {
        if (!condition) throw invalid();
    }

    /** Decode UTF-8 with REPORT semantics. A replacement character may change an idempotency key. */
    public static JsonObject parse(byte[] utf8) {
        require(utf8 != null && utf8.length <= MAX_JSON_BYTES);
        try {
            return parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(utf8)).toString());
        } catch (CharacterCodingException invalidUtf8) {
            throw invalid();
        }
    }

    /** Parse exactly one object. Limits count UTF-8 bytes and nested containers including the root. */
    public static JsonObject parse(String text) {
        require(text != null && text.length() <= MAX_JSON_BYTES && text.getBytes(StandardCharsets.UTF_8).length <= MAX_JSON_BYTES);
        require(validUnicode(text));
        var parser = new Parser(text);
        JsonElement root = parser.value(0);
        parser.space();
        require(root.isJsonObject() && parser.index == text.length());
        return root.getAsJsonObject();
    }

    public static boolean alias(String value) { return value != null && ID_PATTERN.matcher(value).matches(); }

    public static String id(String value) {
        require(alias(value));
        return value;
    }

    public static String id(JsonObject object, String key) { return id(string(object, key)); }

    public static void only(JsonObject object, String... keys) {
        require(object != null && Set.of(keys).containsAll(object.keySet()));
    }

    public static JsonObject object(JsonObject value, String key) {
        require(value != null && value.has(key) && value.get(key).isJsonObject());
        return value.getAsJsonObject(key);
    }

    public static JsonPrimitive scalar(JsonObject value, String key) {
        require(value != null && value.has(key) && value.get(key).isJsonPrimitive());
        return value.getAsJsonPrimitive(key);
    }

    public static String string(JsonObject value, String key) {
        JsonPrimitive item = scalar(value, key);
        require(item.isString());
        return item.getAsString();
    }

    public static boolean flag(JsonObject value, String key) {
        JsonPrimitive item = scalar(value, key);
        require(item.isBoolean());
        return item.getAsBoolean();
    }

    public static int integer(JsonObject value, String key) {
        JsonPrimitive item = scalar(value, key);
        require(item.isNumber());
        long number = decodeLong(item.getAsString());
        require(number <= Integer.MAX_VALUE);
        return (int) number;
    }

    /** A finite, non-negative float, e.g. heat or an authorized health reading. */
    public static float reading(JsonObject value, String key) {
        JsonPrimitive item = scalar(value, key);
        require(item.isNumber());
        float number = item.getAsFloat();
        require(Float.isFinite(number) && number >= 0);
        return number;
    }

    public static String encodeLong(long value) {
        require(value >= 0);
        return Long.toString(value);
    }

    /** Canonical base 10 only, no signs, leading zeroes, exponents or implicit rounding. */
    public static long decodeLong(String value) {
        require(value != null && DECIMAL.matcher(value).matches());
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException overflow) {
            throw invalid();
        }
    }

    public static String encodeTick(long tick) { return encodeLong(tick); }
    public static long decodeTick(String text) { return decodeLong(text); }
    /** Amounts are already in internal units. Do not apply the scale a second time. */
    public static String encodeFixed(long units) { return encodeLong(units); }
    public static long decodeFixed(String text) { return decodeLong(text); }
    public static long amount(JsonObject value, String key) { return decodeFixed(string(value, key)); }
    public static long tick(JsonObject value, String key) { return decodeTick(string(value, key)); }

    private static boolean validUnicode(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i == text.length() || !Character.isLowSurrogate(text.charAt(i))) return false;
            } else if (Character.isLowSurrogate(c)) return false;
        }
        return true;
    }

    // Gson 2.10's tree parser accepts duplicate keys, case-insensitive literals and lenient syntax.
    // Recognize the JSON grammar before inserting values into the Gson tree.
    private static final class Parser {
        private final String text;
        private int index;

        Parser(String text) { this.text = text; }

        private void space() {
            while (index < text.length() && " \t\r\n".indexOf(text.charAt(index)) >= 0) index++;
        }

        private boolean take(char c) {
            if (index == text.length() || text.charAt(index) != c) return false;
            index++;
            return true;
        }

        private JsonElement value(int depth) {
            space();
            require(index < text.length());
            return switch (text.charAt(index)) {
                case '{' -> object(depth + 1);
                case '[' -> array(depth + 1);
                case '"' -> new JsonPrimitive(quoted());
                case 'n' -> literal("null", JsonNull.INSTANCE);
                case 't' -> literal("true", new JsonPrimitive(true));
                case 'f' -> literal("false", new JsonPrimitive(false));
                default -> number();
            };
        }

        private JsonObject object(int depth) {
            require(depth <= MAX_DEPTH && take('{'));
            JsonObject result = new JsonObject();
            space();
            if (take('}')) return result;
            do {
                space();
                String name = quoted();
                space();
                require(!result.has(name) && take(':'));
                result.add(name, value(depth));
                space();
            } while (take(','));
            require(take('}'));
            return result;
        }

        private JsonArray array(int depth) {
            require(depth <= MAX_DEPTH && take('['));
            JsonArray result = new JsonArray();
            space();
            if (take(']')) return result;
            do {
                result.add(value(depth));
                space();
            } while (take(','));
            require(take(']'));
            return result;
        }

        private JsonElement literal(String token, JsonElement value) {
            require(text.startsWith(token, index));
            index += token.length();
            return value;
        }

        private JsonPrimitive number() {
            var match = NUMBER.matcher(text).region(index, text.length());
            require(match.lookingAt());
            index = match.end();
            try {
                var value = new BigDecimal(match.group());
                require(Double.isFinite(value.doubleValue()));
                return new JsonPrimitive(value);
            } catch (NumberFormatException overflow) {
                throw invalid();
            }
        }

        private String quoted() {
            require(take('"'));
            var out = new StringBuilder();
            while (index < text.length()) {
                char c = text.charAt(index++);
                if (c == '"') {
                    String value = out.toString();
                    require(validUnicode(value));
                    return value;
                }
                require(c >= 0x20);
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                require(index < text.length());
                char escape = text.charAt(index++);
                out.append(switch (escape) {
                    case '"', '/', '\\' -> escape;
                    case 'b' -> '\b';
                    case 'f' -> '\f';
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    case 'u' -> hex();
                    default -> throw invalid();
                });
            }
            throw invalid();
        }

        private char hex() {
            require(index + 4 <= text.length());
            int code = 0;
            for (int i = 0; i < 4; i++) {
                char c = text.charAt(index++);
                int digit = Character.digit(c, 16);
                require(c < 128 && digit >= 0);
                code = code * 16 + digit;
            }
            return (char) code;
        }
    }
}
