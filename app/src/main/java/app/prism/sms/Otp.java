package app.prism.sms;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Otp {
    private static final String LABEL = "(?:OTP(?:\\s+(?:code|number))?|one[- ]time (?:pass(?:word|code)|code|PIN)|(?:verification|security|login|authentication|sign[- ]in|access) code|passcode)";
    private static final String CODE = "(?<![\\w.,])([0-9]{3}[ -][0-9]{3}|[0-9]{4,8})(?![\\w]|[.,][0-9]|-[0-9])";
    private static final String SEPARATOR = "[\\s:#=–-]*";
    private static final Pattern AFTER = Pattern.compile("\\b" + LABEL + "\\b(?:\\s+is)?" + SEPARATOR + CODE, Pattern.CASE_INSENSITIVE);
    private static final Pattern BEFORE = Pattern.compile(CODE + "\\s+(?:is\\s+)?(?:(?:your|the)\\s+)?(?:[\\p{L}][\\p{L}-]*\\s+){0,2}" + LABEL + "\\b", Pattern.CASE_INSENSITIVE);
    private static final String PURPOSE_PREFIX = "\\b" + LABEL + "\\s+(?:for|to)\\s+[^.!?\\n]{1,100}?";
    private static final Pattern FOR_PURPOSE = Pattern.compile(PURPOSE_PREFIX + "\\s+is\\b" + SEPARATOR + CODE, Pattern.CASE_INSENSITIVE);
    private static final Pattern AFTER_COLON = Pattern.compile(PURPOSE_PREFIX + ":" + SEPARATOR + CODE, Pattern.CASE_INSENSITIVE);
    private static final Pattern PERSONAL_CODE = Pattern.compile("\\byour\\s+code\\s+is\\b" + SEPARATOR + CODE, Pattern.CASE_INSENSITIVE);

    private static final Pattern PURPOSE = Pattern.compile("\\b(?:use|enter)\\s+" + CODE + "\\s+to\\s+(?:verify|authenticate|log in|sign in|confirm)\\b", Pattern.CASE_INSENSITIVE);

    static Matcher matchCode(String text) {
        // A colon can also introduce a reference number, so prefer explicit code wording.
        for (Pattern pattern : new Pattern[]{AFTER, FOR_PURPOSE, BEFORE, PURPOSE, PERSONAL_CODE, AFTER_COLON}) {
            Matcher match = pattern.matcher(text);
            if (match.find()) return match;
        }
        return null;
    }

    static String digits(String displayed) { return displayed.replace(" ","").replace("-",""); }
}

