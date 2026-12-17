package app.prism.sms;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static app.prism.sms.SmsLexicon.Hint.*;

/** Local phrase index. Match whole tokens across punctuation, spaces and line breaks. */
final class SmsLexicon {
    enum Hint {
        BANK_NAME, BANK_TERM, BANK_WORD, NON_BANK, MONEY, MONEY_VERB, PAYMENT, RESULT,
        REFERENCE, REFUND, REFUND_POLICY, DUE, FUTURE, CASHBACK, PROMO, OFFER,
        EMPLOYER, BRAND, CAREER, JOB_EVENT, ALERT, NOTICE, COMPANY_NOTICE,
        ORDER_EVENT, SHIPMENT, TRIP, STATUS, BILL
    }
    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{M}\\p{Nd}]+");
    private static final class Node {
        final Map<String,Node> children = new HashMap<>();
        final EnumSet<Hint> hints = EnumSet.noneOf(Hint.class);
    }
    private static final Node ROOT = new Node();

    private static void index(Hint hint,String phrases) {
        for (String phrase : phrases.split("\\|")) {
            Node node = ROOT;
            for (String part : phrase.split(" ")) {
                node = node.children.computeIfAbsent(part,k -> new Node());
            }
            node.hints.add(hint);
        }
    }

    static EnumSet<Hint> find(String lowerCaseText) {
        List<String> words = new ArrayList<>();
        Matcher token = TOKEN.matcher(lowerCaseText);
        while (token.find()) words.add(token.group());
        EnumSet<Hint> result = EnumSet.noneOf(Hint.class);
        for (int i=0; i<words.size(); i++) {
            Node node = ROOT;
            for (int j=i; j<words.size(); j++) {
                node = node.children.get(words.get(j));
                if (node == null) break;
                result.addAll(node.hints);
                if (node.children.isEmpty()) break;
            }
        }
        return result;
    }

    static {
        // Bank names, common SMS spellings and acronyms. Keep ambiguous words
        // such as Axis, Federal and Yes paired with a banking term.
        index(BANK_NAME,
            "state bank of india|sbi|sbicard|sbi card|yono|bank of baroda|bob world|punjab national bank|pnb|"
          + "canara bank|bank of india|union bank of india|central bank of india|indian bank|indian overseas bank|"
          + "bank of maharashtra|uco bank|punjab and sind bank|punjab sind bank|iob|nabard|reserve bank of india|rbi|"
          + "hdfc|hdfcbank|icici|icicibank|axis bank|axisbank|kotak|indusind|idfc|idfcfirst|idbi|yes bank|yesbank|"
          + "federal bank|bandhan bank|csb bank|city union bank|dcb bank|dhanlaxmi bank|j k bank|jammu kashmir bank|"
          + "karnataka bank|karur vysya|nainital bank|rbl bank|south indian bank|tamilnad mercantile bank|"
          + "small finance bank|au sfb|aubank|equitas|esaf bank|ujjivan|suryoday|jana bank|utkarsh bank|"
          + "payments bank|payment bank|ippb|gramin bank|grameena bank|cooperative bank|co operative bank|"
          + "citi bank|citibank|hsbc|standard chartered|sc bank|dbs bank|deutsche bank|american express|amex|"
          + "bank of america|barclays|wells fargo|chase bank|capital one|natwest|bajaj finserv|bajaj finance|"
          + "एचडीएफसी|एसबीआई|आईसीआईसीआई|भारतीय स्टेट बैंक");
        index(BANK_WORD,"bank|बैंक");
        index(NON_BANK,"power bank|river bank|blood bank|food bank|question bank|piggy bank|blood donation");
        index(BANK_TERM,
            "banking|netbanking|internetbanking|mobilebanking|ebanking|banker|passbook|chequebook|cheque|cheques|"
          + "savings account|current account|salary account|savings ac|a c|acct no|account number|account no|account balance|"
          + "account statement|monthly statement|e statement|estatement|statement generated|statement is ready|"
          + "debit card|credit card|atm card|rupay|card ending|card limit|credit limit|credit score|cibil|"
          + "available balance|available bal|avail bal|avl bal|avbl bal|avl balance|avail balance|avlbl bal|closing balance|"
          + "ledger balance|bal inr|bal rs|account opening|loan application|card application|card statement|credit report|"
          + "minimum balance|insufficient funds|insufficient balance|lien amount|overdraft|fixed deposit|term deposit|"
          + "recurring deposit|fd maturity|interest rate|loan|loans|emi|emis|equated monthly instalment|mortgage|"
          + "amount due|minimum due|payment due|payment reminder|bill due|bill payment|due date for payment|outstanding amount|"
          + "ifsc|micr|cif no|kyc|ekyc|rekyc|atm|imps|neft|rtgs|upi|upiid|vpa|nach|enach|ecs mandate|autopay|"
          + "auto debit|standing instruction|demat|mutual fund|sip instalment|nominee registration|positive pay|"
          + "बैंकिंग|खाता|खाते|बचत खाता|ऋण|किस्त|शेष राशि|क्रेडिट कार्ड|डेबिट कार्ड|यूपीआई");

        index(MONEY,
            "debited|credited|refunded|reimbursed|reversed to|amount reversed|refund processed|"
          + "payment sent|payment received|received payment|sent payment|received your payment|payment made|"
          + "payment has been received|payment has been sent|payment was received|payment was sent|payment credited|"
          + "sent money|money sent|money received|received money|funds received|funds sent|funds transferred|money transferred|"
          + "amount paid|amount received|paid successfully|successfully paid|successfully transferred|payment acknowledgement|"
          + "salary deposited|cheque cleared|loan disbursed|cash deposited|auto debit successful|cash withdrawn|"
          + "money deducted|amount deducted|amount transferred|fund transfer successful|payment complete|transaction complete|"
          + "भुगतान सफल|भुगतान प्राप्त|पैसे भेजे|राशि प्राप्त|राशि जमा|डेबिट किया|क्रेडिट किया|कट गए|खाते से कटे");
        index(MONEY_VERB,
            "spent|paid|transferred|withdrawal|withdrawn|deposited|charged|deducted|deduction|disbursed|"
          + "reversal|reversed|purchased|remitted|collected|debitedfrom|भेजे|जमा हुए|निकाले|काटे गए");
        index(PAYMENT,
            "payment|payments|transaction|txn|txns|trxn|txfr|transfer|withdrawal|cash deposit|cash withdrawal|money transfer|"
          + "purchase|recharge|mandate execution|भुगतान|लेनदेन");
        index(RESULT,
            "successful|successfully|success|failed|unsuccessful|declined|rejected|reversed|completed|"
          + "confirmed|processed|processing|initiated|pending|cancelled|canceled|approved|settled|done|सफल|विफल|असफल");
        index(REFERENCE,
            "upi ref|upi reference|upi txn|upi transaction|txn id|transaction id|transaction ref|txn ref|transaction no|"
          + "payment id|payment ref|imps ref|neft ref|rtgs ref|utr no|utr number|utr|rrn");
        index(REFUND,"refund|refunds|refund initiated|refund status|रिफंड|धनवापसी");
        index(REFUND_POLICY,"refund policy|refund terms|eligible for a refund|how to get a refund|no refund|refund guarantee");
        index(DUE,"payment reminder|payment due|is due|will be due|due on|overdue|minimum due|amount due|due date|"
          + "please pay|pay before|pay by|pay your|reminder to pay|scheduled for debit|scheduled payment|upcoming payment|"
          + "complete your payment|make your payment|pay now|payment request|collect request|payment link|requested money");
        index(BILL,"bill|invoice|instalment|installment|premium|बिल");
        index(FUTURE,"will be debited|will be credited|will be deducted|to be debited|to be credited|will be charged|"
          + "will be paid|will be sent|will be transferred|will be withdrawn|will get credited|shall be debited|"
          + "scheduled to be|to be paid|will be collected|to be deducted|will be deposited|to be charged|autopay reminder|"
          + "will debit|will deduct|will credit|scheduled debit|will be auto debited|upcoming debit");
        index(CASHBACK,"cashback|cash back|कैशबैक");

        index(PROMO,
            "discount|discounts|discounted|sale|clearance|flash sale|final sale|megadeal|deals|deal of the day|special deal|"
          + "best deal|limited deal|limited time|last chance|ends tonight|ends today|hurry|while stocks last|limited stock|"
          + "limited period|limited seats|early bird|festive savings|save big|save up to|save upto|get up to|get upto|"
          + "shop now|order now|buy now|book now|grab now|claim now|claim your reward|shop today|shop online|"
          + "buy one get one|buy 1 get 1|bogo|buy 2 get|free gift|free trial|free shipping|free delivery|free sample|"
          + "coupon|coupons|couponcode|promo|promocode|promo code|promotional|use code|use coupon|voucher code|"
          + "redeem now|redeem code|gift voucher|referral bonus|refer and earn|refer a friend|invite friends|"
          + "get cashback|earn cashback|instant cashback|assured cashback|get extra|win big|chance to win|"
          + "pre approved|preapproved|instant loan|zero processing fee|no cost emi|lifetime free|lowest price|"
          + "starting at|starts at just|prices start|price drop|exclusive price|deal ends|doorbuster|"
          + "subscribe now|upgrade now|subscribe today|special price|sign up now|exclusive access|buy more save more|"
          + "recharge now|unsubscribe|opt out|stop receiving|sms stop|reply stop|coupon code|apply code|voucher worth|"
          + "छूट|ऑफर|खरीदें|कूपन|आज ही|फ्री डिलीवरी|बिक्री");
        index(OFFER,"offer|offers|offering|apply now|voucher|cash back|cashback|reward points|limited time only");

        // A fulfilment event can include a discount for the next order. Bare
        // nouns like "order" or "flight" need a second, independent status clue.
        index(ORDER_EVENT,
            "out for delivery|out for pickup|delivery attempted|delivery attempt|delivery failed|delivery rescheduled|"
          + "delivery was unsuccessful|delivery is scheduled|delivery partner|delivery agent|delivery executive|"
          + "order confirmed|order is confirmed|order has been confirmed|order placed|order shipped|order delivered|"
          + "order cancelled|order canceled|order is on the way|order has been shipped|order has been delivered|"
          + "return pickup|return pick up|pickup scheduled|pickup is scheduled|ready for pickup|ready for collection|"
          + "track your shipment|track your package|track your order|expected delivery|estimated delivery|"
          + "booking confirmed|booking is confirmed|booking cancelled|booking canceled|reservation confirmed|"
          + "ticket confirmed|boarding pass|boarding gate|boarding point|departure gate|web check in|"
          + "coach position|train rescheduled|train cancelled|flight rescheduled|flight cancelled|"
          + "flight delayed|driver is arriving|driver has arrived|cab is arriving|ride has started|"
          + "डिलीवरी के लिए|डिलीवर हो गया|ऑर्डर की पुष्टि|बुकिंग कन्फर्म|ट्रेन रद्द|ट्रेन का समय");
        index(SHIPMENT,
            "order|orders|shipment|consignment|parcel|package|courier|awb|waybill|tracking id|tracking number|"
          + "return request|exchange request|delivery of|डिलीवरी|ऑर्डर|पार्सल");
        index(TRIP,
            "booking|reservation|hotel stay|flight|train|journey|bus ticket|travel ticket|itinerary|pnr|"
          + "your ride|your cab|your trip|your bus|ट्रेन|उड़ान|यात्रा|बुकिंग|टिकट");
        index(STATUS,
            "shipped|dispatched|despatched|in transit|picked up|packed|arriving|arrives|will arrive|"
          + "arrived at|on the way|on its way|has reached|reached your|being prepared|delivered|deliver today|"
          + "expected by|expected on|estimated arrival|attempted|placed|confirmed|cancelled|canceled|"
          + "rescheduled|delayed|running late|postponed|departs|departing|departure|boarding|check in|"
          + "check out|waitlisted|waitlist|chart prepared|platform no|cnf|rac|wl|trn|train no|journey date|"
          + "रद्द|रवाना|पहुंचेगा|डिलीवर|विलंबित|पुष्टि");

        // Career and urgent events can be recognised even when the employer is unknown.
        index(JOB_EVENT,
            "offer letter|letter of offer|job offer|offer of employment|employment offer|offer of appointment|"
          + "appointment letter|internship offer|placement offer|joining letter|joining date|date of joining|"
          + "accept your offer|accept the offer|candidate portal|onboarding documents|onboarding process|"
          + "shortlisted|short listed|interview scheduled|interview is scheduled|interview invitation|interview invite|"
          + "for an interview|interview slot|interview round|interview has been|interview rescheduled|"
          + "background verification|background check|selected for the role|selected for the position|"
          + "employment contract|employment agreement|relieving letter|experience letter|final settlement|"
          + "नियुक्ति पत्र|साक्षात्कार|नौकरी का प्रस्ताव");
        index(CAREER,
            "job application|your candidature|recruitment|recruiter|hiring|interview|careers|onboarding|on boarding|"
          + "employment|internship|job opening|job opportunity|job opportunities|employment opportunities|job alert|walk in interview|placement drive|"
          + "dear candidate|selection process|reporting manager|reporting location|hr department|next round|technical round|"
          + "hr team|human resources|hiring manager|talent acquisition|campus placement|joining formalities|"
          + "document verification|skill assessment|online assessment|coding test|assessment link|assessment round|"
          + "employment application|job selection|campus drive|recruitment drive|work permit|offer acceptance|"
          + "payroll|payslip|pay slip|salary slip|salary revision|form 16|provident fund|epfo|uan activated");
        index(ALERT,
            "security alert|fraud alert|suspicious activity|suspicious login|suspicious transaction|"
          + "unauthorized transaction|unauthorised transaction|unusual activity|unusual sign in|new login|"
          + "login attempt|login alert|sign in alert|new sign in|new device signed in|password changed|password was changed|"
          + "account locked|account blocked|account is locked|account is blocked|account has been blocked|"
          + "account has been locked|account suspended|account suspended temporarily|account compromised|"
          + "emergency alert|weather warning|evacuation notice|सुरक्षा अलर्ट|आपातकालीन चेतावनी");
        index(NOTICE,
            "action required|immediate action required|urgent action|important notice|important update|important message|final notice|"
          + "deadline|last date to submit|submit your documents|legal notice|court hearing|summons|"
          + "appointment reminder|appointment confirmed|appointment is confirmed|confirmed appointment|appointment is scheduled|appointment scheduled|"
          + "appointment has been|appointment booked|appointment cancelled|doctor appointment|medical report|"
          + "lab report|test results are ready|vaccination appointment|insurance renewal|policy renewal|"
          + "meeting reminder|meeting scheduled|reminder for your appointment|appointment tomorrow|"
          + "plan expires|validity expires|subscription expires|renewal reminder|passport application|"
          + "passport appointment|police verification|visa application|visa appointment|aadhaar update|"
          + "income tax notice|itr filed|itr verified|tax return|tax filing|gst notice|challan issued|"
          + "admit card|entrance exam|exam date|exam schedule|last date for|exam result|exam scheduled|exam postponed|hall ticket|admission confirmed|"
          + "महत्वपूर्ण सूचना|अंतिम तिथि|प्रवेश पत्र|नियुक्ति");
        index(COMPANY_NOTICE,
            "your application|your profile|your account|your access|your request|your registration|your assessment|"
          + "application status|application has been|application is under review|application received|"
          + "your offer|your interview|your subscription|welcome to|thank you for applying|registration confirmed|"
          + "please confirm|please review|please submit|required documents|documents required|verify your|"
          + "invited to|has invited|scheduled|assessment|orientation|application id|employee id|team update|greetings from|employee benefits|hr update|"
          + "received an offer|pleased to offer|pleased to inform|congratulations|reporting time");

        // Names of common employers, including IT services, consulting and industrial firms.
        index(EMPLOYER,
            "tcs|tata consultancy services|infosys|infy|wipro|hcltech|hcl technologies|hcl tech|cognizant|tata technologies|wipro technologies|"
          + "accenture|capgemini|tech mahindra|techmahindra|ltimindtree|mindtree|lti mindtree|mphasis|"
          + "persistent systems|coforge|hexaware|zensar|birlasoft|cyient|happiest minds|tata elxsi|ltts|"
          + "larsen toubro|larsen and toubro|l t technology|genpact|concentrix|teleperformance|cgi india|"
          + "deloitte|kpmg|ernst young|ernst and young|pwc|pricewaterhousecoopers|grant thornton|"
          + "mckinsey|bain company|boston consulting group|bcg|bain and company|oliver wyman|"
          + "ibm|red hat|vmware|salesforce|adobe|servicenow|workday|atlassian|intuit|nvidia|qualcomm|"
          + "broadcom|cisco|juniper networks|palo alto networks|crowdstrike|databricks|cloudflare|"
          + "dell technologies|hewlett packard|motorola solutions|nutanix|synopsys|applied materials|"
          + "goldman sachs|jp morgan|jpmorgan|morgan stanley|wells fargo careers|blackrock|ubs|"
          + "mastercard|fidelity investments|s p global|deutsche bank careers|nasdaq|"
          + "tata motors|tata steel|tata power|mahindra and mahindra|aditya birla group|reliance industries|"
          + "adani group|jsw steel|hindustan unilever|unilever|procter gamble|procter and gamble|"
          + "siemens|bosch|honeywell|schneider electric|general electric|general motors|abb india|abbott|"
          + "airbus|boeing|rolls royce|mercedes benz|volkswagen|ericsson|nokia|philips|"
          + "pfizer|novartis|astrazeneca|johnson johnson|dr reddy s|sun pharma|cipla|biocon|"
          + "thermo fisher|optum|unitedhealth group|medtronic|epam|globallogic|ntt data|thoughtworks|"
          + "publicis sapient|virtusa|kpit|rackspace|sutherland|wns global|nagarro|freshworks|zoho");
        // Product names and common words need a second signal, e.g. "Apple" + "your application".
        index(BRAND,
            "amazon|aws|google|alphabet|microsoft|apple|meta|facebook|instagram|whatsapp|netflix|linkedin|"
          + "oracle|sap|intel|amd|hp|dell|samsung|sony|tesla|openai|anthropic|uber|airbnb|stripe|paypal|"
          + "ey|hcl|cts|l t|visa|jio|airtel|vodafone|reliance|tata|mahindra|maruti suzuki|hyundai|"
          + "flipkart|myntra|meesho|swiggy|zomato|blinkit|zepto|ola|paytm|phonepe|razorpay|cred|"
          + "walmart|target|tesco|nestle|coca cola|pepsico|itc|amway|adidas|nike|naukri|indeed|foundit");
    }
}
