package app.prism.sms;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;

final class Reading {
    static final Pattern AMOUNT = Pattern.compile("(?:₹|\\$|€|£|\\bINR\\s*|\\bRs\\.?\\s*)\\s*\\d[\\d,]*(?:\\.\\d{1,2})?",Pattern.CASE_INSENSITIVE);

    static URI webAddress(String value) {
        try {
            URI uri=new URI(value);
            String scheme=uri.getScheme();
            if ((! "https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))
                || uri.getHost()==null || uri.getRawUserInfo()!=null || uri.getPort()>65535) return null;
            return uri;
        } catch (URISyntaxException invalid) { return null; }
    }
}
