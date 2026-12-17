package app.prism.sms;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import app.prism.sms.SmsLexicon.Hint;
import static app.prism.sms.SmsLexicon.Hint.*;

enum Category {
    GENERAL("General"), OTP("OTPs"), BANKING("Banking"), TRANSACTIONS("Transactions"),
    PROMOTIONS("Promotions"), IMPORTANT("Important"), PERSONAL("Personal"),
    ORDERS("Orders & Travel"), ALERTS("Alerts & Reminders");

    final String label;
    Category(String label) { this.label = label; }

    private static Pattern words(String expression) {
        return Pattern.compile("\\b(?:" + expression + ")\\b", Pattern.CASE_INSENSITIVE);
    }
    private static final Pattern CODE = words("otp|one[- ]time (?:password|passcode|code)|verification code");
    private static final Pattern DIGITS = words("[0-9]{4,8}");

    // A conversation filter, independent of message content. Exclude short codes,
    // service commands and alphanumeric commercial headers. No contacts permission needed.
    static boolean personalNumber(String address) {
        if (address==null) return false;
        int digits=0;
        boolean international=false;
        for (int i=0;i<address.length();i++) {
            char c=address.charAt(i);
            if (c>='0' && c<='9') digits++;
            else if (c=='+' && digits==0 && !international) international=true;
            else if (c!=' ' && c!='(' && c!=')' && c!='.' && c!='-') return false;
        }
        return digits>=(international ? 8 : 10) && digits<=15;
    }

    // Typical Indian headers have a routing prefix and an optional communication suffix.
    private static final Pattern HEADER = Pattern.compile("^(?:[a-z]{2}-)?([a-z0-9]{3,12})(?:-([pstg]))?$");
    private static final Set<String> BANK_IDS = ids(
        "hdfcbk hdfcbn hdfcbkcc hdfccc hdfc hdfcbank hdfcln hdfcba icicib icicbk icicibk icicdc icicic icici "
      + "sbi sbiinb sbiatm sbiupi sbipsg sbicrd sbicard sbitxn sbibnk sbiint sbiyng sbiyono sbimsb sbicms sbicps sbisms "
      + "axisbk axisbn axiscc axislb axisbank kotakb kotak kotakm kotakl kmbl idfcfb idfcbk idfcfr idfcfirst "
      + "pnb pnbbnk pnbsms pnbupi pnbibk bobtxn bobibn bobbnk bobind bobsms bankbaroda canbnk canara canrbk "
      + "unionb unionbk ubin boiind boitxn boibnk indianb indbnk iobchn iobbnk ucoebk ucobnk cbinbk centbk "
      + "mahbnk pnsbnk idbibk idbibs yesbnk yesbk indusb indusind rblbnk rblcrd fedbnk fedbkn ktkkbk "
      + "aubank aubnkg bandhn bndbnk eqtbnk equits ujjivn ippbip ippbns paytmb paytmk dbsbnk hsbcin citiin scbank amexin");
    private static final Set<String> EMPLOYER_IDS = ids(
        "tcs tcsion tcshr tcsrec tcshrm infy infosy infsys infyhr wipro wiproh hcltec hclhr accent accntr "
      + "cogniz cognzt capgem techmh mahtec deloit ibmind kpmgin mindtr ltimnd hirist naukri linked lnkdin");
    private static Set<String> ids(String names) {
        return new HashSet<>(Arrays.asList(names.toLowerCase(Locale.ROOT).split(" ")));
    }

    private static final Pattern DISCOUNT = Pattern.compile(
        "\\d\\s*%\\s*(?:off|discount|cash\\s*back|savings?)\\b|\\d\\s*(?:rs\\.?\\s*)?off\\b|"
      + "\\b(?:save|flat|get)\\s*(?:rs\\.?|inr|₹)?\\s*\\d[\\d,.]*\\s*%");
    private static final String CURRENCY = "(?:₹|[$€£]|\\b(?:inr|rs\\.?|rupees|usd|eur|gbp|रु\\.?))\\s*[:.-]?\\s*";
    private static final Pattern AMOUNT = Pattern.compile(CURRENCY + "\\d|\\d\\s*(?:/-|(?:inr|rs|rupees|रुपये)\\b)");
    private static final Pattern MONEY_SENT = Pattern.compile(
        "\\b(?:sent|received|transferred|paid|spent|withdrawn|charged) (?:an? )?(?:amount of )?" + CURRENCY + "\\d|"
      + CURRENCY + "\\d[\\d,.]*\\s+(?:(?:has been|was|is|successfully) )?(?:sent|received|spent|paid|transferred|withdrawn|charged)\\b");
    private static final Pattern POSTED = words(
        "(?:debited|credited|paid|transferred|withdrawn) (?:to|from|via|by)|(?:credit|debit) alert|"
      + "(?:dr|cr) (?:by|to|from)|(?:upi|neft|imps|rtgs) (?:cr|dr|credit|debit|successful|failed)|"
      + "(?:payment|transaction|txn) (?:was |is |has been )?(?:successful|received|sent|failed|declined|reversed|processed|completed)|"
      + "(?:a/c|ac|acct|account) [x*\\d-]{2,24} (?:dr|cr)");
    private static final Pattern CONCRETE_JOB = words(
        "offer (?:of|for) (?:the |a |an )?(?:role|position|job|internship)|"
      + "offer(?:ing)? you (?:the|a|an) (?:role|position|job|internship)|(?:selected|hired) (?:as|for) (?:a|an|the) (?:role|position|internship)");
    private static final Pattern OFFER_PROMISE = words(
        "(?:get|earn|win|enjoy|claim|avail|unlock) (?:up ?to )?(?:an? |extra |assured |instant )?(?:cash ?back|rewards?|discount|bonus|voucher)|"
      + "(?:get|earn|win|enjoy|claim|avail) (?:up ?to )?(?:₹|rs\\.?|inr)?\\s*\\d[\\d,.]*\\s*(?:cash ?back|off|discount|bonus|rewards?)");
    private static final Pattern CREDIT_PITCH = words(
        "(?:get|earn|win|claim|avail|apply for) [^!?;]{0,48}\\b(?:cash ?back|bonus|rewards?|loan) [^!?;]{0,48}\\b(?:credited|disbursed)");
    private static final Pattern SPACES = Pattern.compile("[\\s\\u00a0\\u2000-\\u200b\\u202f]+");

    static boolean isOtp(String text) {
        return Otp.matchCode(text) != null || (CODE.matcher(text).find() && DIGITS.matcher(text).find());
    }

    static Category detect(String sender,String body) {
        if (body == null || body.trim().isEmpty()) return GENERAL;
        if (isOtp(body)) return OTP;
        String text = SPACES.matcher(body.toLowerCase(Locale.ROOT)).replaceAll(" ");
        EnumSet<Hint> h = SmsLexicon.find(text);
        String origin = sender == null ? "" : sender.trim().toLowerCase(Locale.ROOT);
        Matcher header = HEADER.matcher(origin);
        String entity = origin, kind = null;
        if (header.matches()) {
            entity = header.group(1);
            kind = header.group(2);
        }
        if (h.contains(ALERT)) return ALERTS;
        if ("p".equals(kind)) return PROMOTIONS;
        if (h.contains(JOB_EVENT) || CONCRETE_JOB.matcher(text).find()) return ALERTS;

        EnumSet<Hint> name = !entity.isEmpty() && Character.isLetter(entity.charAt(0))
            ? SmsLexicon.find(entity) : EnumSet.noneOf(Hint.class);
        boolean financial = BANK_IDS.contains(entity) || name.contains(BANK_NAME) || name.contains(BANK_WORD)
            || h.contains(BANK_NAME) || h.contains(BANK_TERM)
            || (h.contains(BANK_WORD) && !h.contains(NON_BANK));
        boolean amount = AMOUNT.matcher(text).find();
        boolean offer = h.contains(PROMO) || DISCOUNT.matcher(text).find() || OFFER_PROMISE.matcher(text).find();
        boolean refund = h.contains(REFUND) && !h.contains(REFUND_POLICY);
        boolean reminder = h.contains(DUE) || h.contains(FUTURE);

        // A receipt can carry a coupon in its footer. Conversely, promises of
        // future cashback and upcoming debits are not proof of money movement.
        if (refund && (amount || h.contains(RESULT))) return TRANSACTIONS;
        if (!reminder && amount && MONEY_SENT.matcher(text).find()) return TRANSACTIONS;
        if (h.contains(MONEY) && CREDIT_PITCH.matcher(text).find()) return PROMOTIONS;
        if (offer && h.contains(CASHBACK) && !POSTED.matcher(text).find()) return PROMOTIONS;
        if (h.contains(MONEY) && !h.contains(FUTURE)) return TRANSACTIONS;
        if (!reminder && (h.contains(PAYMENT) || financial || amount) && POSTED.matcher(text).find()) return TRANSACTIONS;
        if (h.contains(ORDER_EVENT)) return ORDERS;
        if (offer) return PROMOTIONS;
        // "Order #123 confirmed. Payment by cash on delivery" describes an order.
        // A real payment, reversal or refund for that order takes precedence.
        if (!refund && h.contains(STATUS) && (h.contains(SHIPMENT) || h.contains(TRIP))) return ORDERS;
        boolean movement = h.contains(REFERENCE) || (h.contains(PAYMENT) && h.contains(RESULT))
            || (amount && h.contains(MONEY_VERB));
        if (refund || (!reminder && movement)) return TRANSACTIONS;
        if (financial && reminder) return BANKING;
        if (h.contains(CAREER) || h.contains(NOTICE) || "g".equals(kind)) return ALERTS;
        boolean employer = h.contains(EMPLOYER) || name.contains(EMPLOYER) || EMPLOYER_IDS.contains(entity);
        if (!financial && h.contains(COMPANY_NOTICE) && (employer || h.contains(BRAND) || name.contains(BRAND))) return ALERTS;
        if (h.contains(OFFER)) return PROMOTIONS;
        if (financial || (reminder && (h.contains(PAYMENT) || h.contains(BILL) || amount))) return BANKING;
        return GENERAL;
    }

    // Individual and learned corrections may override OTPs. Sender defaults may not.
    // Important remains independent from purpose and Personal membership.
    static Category resolve(Category automatic,Category correction,Category sender,boolean personal) {
        if (correction!=null && correction!=IMPORTANT) return correction;
        if (automatic==OTP) return OTP;
        if (sender!=null && sender!=IMPORTANT) return sender;
        return personal ? PERSONAL : automatic;
    }
}
