package app.prism.sms;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;

/** Conservative, sender-scoped template matching. The caller checks sender identity. */
final class SmsPattern {
    private SmsPattern() {}
    private static final Pattern LINK = Pattern.compile(
        "(?:https?://|www\\.)\\S+|(?<!\\S)\\S+@\\S+|\\b[\\w.-]{1,80}\\.(?:com|in|co|net|org|ly|me|app)\\b(?:/\\S*)?");
    private static final Pattern ACCOUNT = Pattern.compile("\\ba\\s*/\\s*c\\b");
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}\\p{Nd}]+");
    private static final Pattern VARIABLE = Pattern.compile(
        ".*\\p{Nd}.*|x+|rs|inr|rupees?|usd|eur|gbp|रु|रुपये|am|pm|ist|"
      + "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|"
      + "sep(?:t|tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?|"
      + "mon(?:day)?|tue(?:sday)?|wed(?:nesday)?|thu(?:rsday)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?");
    private static final Set<String> FILLER = words(
        "a an the is are was were has have been your our dear hello please kindly");
    // A differing action must never disappear in a fuzzy match, even in a long
    // notification with an identical disclaimer or footer.
    private static final Set<String> ACTIONS = words(
        "credit credited cr debit debited dr deducted spent charged paid transferred withdrawn deposited "
      + "received sent refund refunded reversal reversed initiated processed pending failed failure declined "
      + "success successful successfully completed cancelled canceled rejected approved overdue due upcoming "
      + "scheduled rescheduled reminder will shall would should be expected request requested "
      + "not never unable unsuccessful denied activated deactivated enabled disabled "
      + "offer offers discount sale coupon promo reward cashback save claim apply eligible "
      + "otp passcode verification login security fraud blocked locked alert "
      + "shipped dispatched delivered delivery delayed confirmed booked renewed "
      + "जमा डेबिट क्रेडिट सफल असफल विफल रिफंड ऑफर छूट");

    private static Set<String> words(String s) { return new HashSet<>(Arrays.asList(s.split(" "))); }
    private static final Base64.Encoder ASCII=Base64.getUrlEncoder().withoutPadding();
    private static final int WIDTH=16; // 96 bits of SHA-256, URL-safe Base64
    private static final int HEADER=2+WIDTH, MAX_WORDS=31, MAX_LENGTH=HEADER+WIDTH*2*MAX_WORDS;

    private static String hash(MessageDigest sha,String text) {
        byte[] bytes=sha.digest(text.getBytes(StandardCharsets.UTF_8));
        return ASCII.encodeToString(Arrays.copyOf(bytes,12));
    }

    static String signature(String body) {
        if (body==null || body.length()>8192) return "";
        String text=Normalizer.normalize(body,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        text=ACCOUNT.matcher(LINK.matcher(text).replaceAll(" ")).replaceAll(" account ");
        Matcher words=WORD.matcher(text);
        List<String> terms=new ArrayList<>();
        StringBuilder actions=new StringBuilder();
        while (words.find()) {
            String word=words.group();
            if (VARIABLE.matcher(word).matches() || FILLER.contains(word)) continue;
            if ("acct".equals(word) || "ac".equals(word)) word="account";
            else if ("ref".equals(word)) word="reference";
            if (ACTIONS.contains(word)) actions.append(word).append(' ');
            terms.add(word);
        }
        int n=terms.size();
        String canonical=String.join(" ",terms);
        if (n<2 || canonical.length()<7) return "";
        MessageDigest sha;
        try { sha=MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        // Version, term count (0 means exact only), action guard and exact template.
        // Hash whole phrases instead of persisting individual word fingerprints.
        StringBuilder result=new StringBuilder("A");
        result.append(Character.forDigit(n<=MAX_WORDS ? n : 0,36))
              .append(hash(sha,actions.toString())).append(hash(sha,canonical));
        if (n>MAX_WORDS) return result.toString();

        // Allow one contiguous change, e.g. a merchant name. Require more
        // context in a generic message that lacks a recognizable action.
        int maxDrop=actions.length()==0 ? (n>=12 ? 2 : n>=7 ? 1 : 0)
                                        : (n>=6 ? 2 : n>=4 ? 1 : 0);
        for (int drop=1;drop<=maxDrop;drop++) {
            for (int start=0;start<=n-drop;start++) {
                StringJoiner variant=new StringJoiner(" ");
                for (int i=0;i<n;i++) if (i<start || i>=start+drop) variant.add(terms.get(i));
                result.append(hash(sha,variant.toString()));
            }
        }
        return result.toString();
    }

    private static boolean valid(String s) {
        return s!=null && s.length()>=HEADER+WIDTH && s.length()<=MAX_LENGTH && s.charAt(0)=='A'
            && (s.length()-HEADER)%WIDTH==0 && Character.digit(s.charAt(1),36)>=0;
    }

    /** 100 for equivalent templates, a positive overlap score for a confident variant, otherwise 0. */
    static int score(String saved,String candidate) {
        if (!valid(saved) || !valid(candidate) || !saved.regionMatches(2,candidate,2,WIDTH)) return 0;
        if (saved.regionMatches(HEADER,candidate,HEADER,WIDTH)) return 100;
        int a=Character.digit(saved.charAt(1),36), b=Character.digit(candidate.charAt(1),36);
        if (a==0 || b==0 || Math.abs(a-b)>2) return 0;
        // Exact hash first, then all one-word omissions, then two-word omissions.
        for (int i=HEADER;i<saved.length();i+=WIDTH) {
            int common=a-(i==HEADER ? 0 : i<=HEADER+a*WIDTH ? 1 : 2);
            int drop=b-common;
            if (drop<0 || drop>2) continue;
            int start=HEADER+WIDTH*(drop==0 ? 0 : drop==1 ? 1 : b+1);
            int stop=Math.min(candidate.length(),start+WIDTH*(drop==0 ? 1 : b-drop+1));
            for (int j=start;j<stop;j+=WIDTH) {
                if (saved.regionMatches(i,candidate,j,WIDTH)) return 200*common/(a+b);
            }
        }
        return 0;
    }
}
