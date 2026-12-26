package dev.foila.rpg.material;

import java.util.regex.Pattern;

/** 萬用字元比對：{@code *} 代表任意多個字、{@code ?} 代表一個字，不分大小寫。 */
public final class Glob {

    private final Pattern pattern;

    public Glob(String glob) {
        StringBuilder re = new StringBuilder();
        for (char c : glob.toCharArray()) {
            switch (c) {
                case '*' -> re.append(".*");
                case '?' -> re.append('.');
                default -> re.append(Pattern.quote(String.valueOf(c)));
            }
        }
        this.pattern = Pattern.compile(re.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    public boolean matches(String s) {
        return s != null && pattern.matcher(s).matches();
    }
}
