package app.prism.sms;

import static app.prism.sms.Category.*;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;

/** Synthetic messages only. Run on the JVM without Android or an SMS provider. */
public final class ClassificationTest {
    private static final String HDFC = "VK-HDFCBK-S";
    private static final String SBI = "BZ-SBIINB-S";
    private static final String ICICI = "AD-ICICIB-S";
    private static final String STORE = "VM-AMAZON-S";
    private static final String PERSON = "+12025550142";
    private final EnumMap<Category, Integer> counts = new EnumMap<>(Category.class);
    private final List<String> failures = new ArrayList<>();
    private int total;

    private void check(Category expected, String sender, String body) {
        total++;
        counts.put(expected, counts.getOrDefault(expected, 0) + 1);
        String example = sender + " | " + body.replace("\n", " / ");
        try {
            Category actual = Category.detect(sender, body);
            if (actual != expected) {
                failures.add("#" + total + " expected " + expected + ", got " + actual + " | " + example);
            }
        } catch (RuntimeException error) {
            failures.add("#" + total + " expected " + expected + ", threw " + error + " | " + example);
        }
    }

    private void examples() {
        // One sender can send all five types. Keep the sender identical on purpose.
        check(BANKING, HDFC, "Your HDFC Bank credit card statement is ready. View it in NetBanking.");
        check(TRANSACTIONS, HDFC, "A/c XX9042 debited by Rs. 650.00 via UPI. Avl Bal Rs. 12,340.00.");
        check(PROMOTIONS, HDFC, "Exclusive offer! Get a pre-approved personal loan from HDFC Bank. Apply now.");
        check(ALERTS, HDFC, "Security alert: We detected suspicious activity on your HDFC Bank account.");
        check(OTP, HDFC, "OTP 004281 for your HDFC Bank credit card payment of INR 999. Do not share.");

        // Preserve the previous OTP forms and priority, including split codes.
        check(OTP, SBI, "783422 is your OTP for SBI Internet Banking.");
        check(OTP, ICICI, "Your OTP for this payment is 991274. Valid for 10 minutes.");
        check(OTP, STORE, "Your verification code is 008 414. Use this to sign in to Amazon.");
        check(OTP, "VM-GOOGLE-S", "123456 is your Google verification code.");
        check(OTP, "AX-ACCENT-S", "Your OTP is 006419 for the Accenture careers portal.");
        check(OTP, "AD-PAYAPP-T", "OTP: 012398 for transaction ID 398001. Never share this code.");

        // Bank identity in the body, common products, account maintenance and bills.
        check(BANKING, SBI, "SBI account statement for December is available in YONO.");
        check(BANKING, ICICI, "ICICI Bank: Your new debit card will be delivered in 5 working days.");
        check(BANKING, "VM-ALERTS-S", "State Bank of India welcomes you. Thank you for choosing us.");
        check(BANKING, "AX-NOTICE-S", "Thank you for banking with Bank of Baroda.");
        check(BANKING, "JD-NOTIFY-S", "Welcome to Axis Bank. Your customer ID will be sent separately.");
        check(BANKING, "JD-NOTIFY-S", "Welcome to Kotak Mahindra Bank.");
        check(BANKING, "AD-NOTICE-S", "Dear customer, your savings account statement is available.");
        check(BANKING, "AD-NOTICE-S", "Your fixed deposit will mature on 18 January.");
        check(BANKING, "VM-ALERTS-S", "Your credit card bill is ready. Minimum amount due: INR 250.");
        check(BANKING, HDFC, "Reminder: Your credit card payment of Rs 2,500 is due on 22 Dec.");
        check(BANKING, SBI, "Your home loan EMI is due on 05 Jan. Please maintain sufficient balance.");
        check(BANKING, ICICI, "Available balance in your savings account is INR 8,540.30.");
        check(BANKING, SBI, "Please update your KYC details at your nearest SBI branch.");
        check(BANKING, "VM-POWER-S", "Your electricity bill is due on 8 January.");
        check(BANKING, HDFC, "Action required. Your EMI is due on 15 Jan. Please maintain account balance.");
        check(BANKING, SBI, "Your UPI AutoPay mandate will be debited for Rs 149 on Monday.");

        // Actual movements of money, payment statuses and refunds from non-bank senders.
        check(TRANSACTIONS, ICICI, "INR 1,299.00 spent on ICICI Bank Credit Card XX4182 at ABC Stores.");
        check(TRANSACTIONS, SBI, "Rs.5000 withdrawn at ATM from A/c XX1189. Available balance Rs.7350.");
        check(TRANSACTIONS, SBI, "Your SBI account XX2341 has been credited with INR 32,500 by NEFT.");
        check(TRANSACTIONS, "AD-PAYAPP-T", "Payment sent to Neha via UPI. Amount ₹400.");
        check(TRANSACTIONS, "AD-PAYAPP-T", "Payment received from Arun. UPI Ref No 123456789012.");
        check(TRANSACTIONS, "AD-PAYAPP-T", "UPI payment of Rs 300 to Corner Cafe was successful.");
        check(TRANSACTIONS, "AD-PAYAPP-T", "You received ₹250 from Priya via UPI.");
        check(TRANSACTIONS, "AD-PAYAPP-T", "You paid ₹450 to Green Market via UPI.");
        check(TRANSACTIONS, "AD-PAYAPP-T", "PAYMENT SUCCESSFUL\nINR 789.50\nReference 510002391072");
        check(TRANSACTIONS, HDFC, "Transaction declined on HDFC Bank debit card ending 2019. Insufficient funds.");
        check(TRANSACTIONS, STORE, "Your refund of ₹799 has been processed to your original payment method.");
        check(TRANSACTIONS, STORE, "Refund initiated for order #AB421. It will reach your account in 3 working days.");
        check(TRANSACTIONS, "AD-FLIPKT-S", "Rs 1,499 has been refunded to your credit card.");
        check(TRANSACTIONS, "VM-RETAIL-S", "Rs 500 credited. Use code DEAL on your next order.");
        check(TRANSACTIONS, STORE, "Your refund of ₹600 was initiated for your cancelled order.");
        check(TRANSACTIONS, "JM-IRCTC-S", "Payment received for your train ticket. Booking confirmed.");
        check(TRANSACTIONS, HDFC, "Your card was charged ₹450 at Metro Rail.");

        // Different purposes from one retail sender, including payment, OTP and ads.
        check(ORDERS, STORE, "Your order #702-228 has shipped. Track it in the app.");
        check(ORDERS, STORE, "Your order is confirmed. Payment by cash on delivery.");
        check(ORDERS, STORE, "Delivery rescheduled. Get 20% off on your next order.");
        check(ORDERS, STORE, "Delivery attempted for your package. Please schedule another time.");
        check(ORDERS, STORE, "Parcel arrives today.");
        check(ORDERS, "VA-EKARTL-S", "Your Flipkart shipment FM123 is OUT FOR DELIVERY. Pay ₹499 via UPI.");
        check(ORDERS, "AD-BLUEDR-S", "AWB 00009872 is in transit to Kolkata.");
        check(ORDERS, "VM-DELHVR-S", "Pickup scheduled for your return on Jan 2.");
        check(ORDERS, "JD-SWIGGY-S", "Order #123456 is being prepared. Estimated time 25 min.");
        check(ORDERS, "AD-FLIPKT-S", "आपका ऑर्डर डिलीवर हो गया है।");
        check(OTP, STORE, "Your OTP is 445290 for delivery of order #A9. Your shipment is out for delivery.");
        check(PROMOTIONS, STORE, "Book now! Get 30% off your first hotel booking.");
        check(PROMOTIONS, "VM-TRAVEL-P", "Enjoy early access to web check-in and more benefits.");

        // Indian rail, bus, flight and hotel messages with and without reference numbers.
        check(ORDERS, "VM-IRCTCI-S", "PNR:1234567890,TRN:12345,DOJ:02-01-27,NDLS to GAYA,3A,CNF/B2/14.");
        check(ORDERS, "VM-IRCTCI-S", "Train 12345 has been rescheduled and departs at 19:40.");
        check(ORDERS, "VM-RAILWY-G", "Train cancelled due to fog.");
        check(ORDERS, "AX-INDIGO-S", "Your flight 6E 905 from CCU to DEL is delayed by 50 minutes.");
        check(ORDERS, "AD-AIRIND-S", "Web check-in is open. Get your boarding pass.");
        check(ORDERS, "VM-REDBUS-S", "Your bus ticket has been confirmed. Boarding point is Esplanade.");
        check(ORDERS, "VM-HOTELS-S", "Booking confirmed for 24 December. Check-in after 11 am.");
        check(ORDERS, "VM-TRAVEL-S", "Your reservation #1234 is cancelled.");

        // A retail brand or a bank name does not turn advertising into an alert.
        check(PROMOTIONS, STORE, "Amazon flash sale! Get 40% OFF electronics. Shop now.");
        check(PROMOTIONS, "VM-RETAIL-P", "LIMITED-TIME OFFER: Buy 1 get 1 free. Ends tonight!");
        check(PROMOTIONS, "AD-SWIGGY-P", "Hungry? Use coupon FOOD100 to get ₹100 off your next order.");
        check(PROMOTIONS, "VM-RETAIL-P", "Flat 50% discount on footwear this weekend.");
        check(PROMOTIONS, "JD-DEALER-P", "Unlock exclusive deals. Use promo code SAVE20 at checkout.");
        check(PROMOTIONS, "AD-MYNTRA-P", "End of season sale. Up to 70% off on top brands.");
        check(PROMOTIONS, ICICI, "Get 10% cashback on your next UPI payment with ICICI Bank. Offer valid till Sunday.");
        check(PROMOTIONS, SBI, "Special offer for SBI credit card holders! Shop now and get 15% off.");
        check(PROMOTIONS, "VM-MICRO-S", "Microsoft 365 is 20% off for a limited time. Buy now.");
        check(PROMOTIONS, "JD-RETAIL-P", "Use code 123456 to get 30% off your first purchase.");

        // Job offers and hiring communications must be distinct from retail offers.
        check(ALERTS, STORE, "Amazon Careers: Your interview is scheduled for 11 AM tomorrow.");
        check(ALERTS, "AX-TCSHRM-S", "TCS Careers: Your offer letter is ready. Sign in to the candidate portal.");
        check(ALERTS, "VM-INFSYS-S", "Infosys: You have been shortlisted for the Software Engineer position.");
        check(ALERTS, "VM-WIPROH-S", "Your Wipro onboarding documents are due tomorrow. Please upload them.");
        check(ALERTS, "AD-RECRUT-S", "Congratulations! You have received a job offer from Accenture.");
        check(ALERTS, "AD-RECRUT-S", "Deloitte has invited you for an interview. Please confirm your availability.");
        check(ALERTS, "VM-HRTEAM-S", "Please review your employment offer and confirm your joining date.");
        check(ALERTS, "VM-HRTEAM-S", "Your background verification is pending. Submit the requested documents.");
        check(ALERTS, "AX-HOSPIT-S", "Appointment confirmed for 10:30 AM on 17 December.");
        check(ALERTS, "VM-GOOGLE-S", "Security alert: A new device signed in to your Google account.");
        check(ALERTS, ICICI, "Fraud alert: An unauthorised transaction was detected on your credit card.");
        check(ALERTS, SBI, "Your SBI account has been locked due to repeated login failures.");
        check(ALERTS, "VM-ALERTS-S", "Emergency alert: Heavy rainfall expected. Avoid flooded roads.");
        check(ALERTS, "VM-ACCT-S", "New sign-in detected on an unfamiliar phone.");
        check(ALERTS, "VM-TELCOM-S", "Your plan expires tomorrow. Renew before midnight.");
        check(ALERTS, "VM-HEALTH-S", "Appointment reminder: Your test is scheduled for 10 AM.");
        check(ALERTS, "VM-UNIV-S", "The deadline to submit your documents is tomorrow.");

        // Ordinary texts and substring lookalikes, including numbers unrelated to OTPs.
        check(GENERAL, PERSON, "Please bring the book at 4.");
        check(GENERAL, PERSON, "The reference number is 123456.");
        check(GENERAL, PERSON, "I received your email. Thanks!");
        check(GENERAL, PERSON, "I sent the photos to your sister yesterday.");
        check(GENERAL, PERSON, "We can meet by the riverbank after lunch.");
        check(GENERAL, PERSON, "The blue card is in the kitchen drawer.");
        check(GENERAL, PERSON, "Please buy some apples on your way home.");
        check(GENERAL, PERSON, "I left my laptop at the office.");
        check(GENERAL, PERSON, "The gate is locked. Call when you arrive.");
        check(GENERAL, PERSON, "Please put the books in alphabetical order.");
        check(GENERAL, PERSON, "Was the train crowded last week?");
        check(GENERAL, PERSON, "I saw the Infosys campus yesterday.");
        check(GENERAL, PERSON, "We can meet at the airport before your flight.");
        check(GENERAL, PERSON, "");

        // Sender IDs, compact transaction formats, Indian languages and ambiguous wording.
        check(BANKING, "VM-AXISBK-S", "Your new customer ID has been generated.");
        check(BANKING, "JD-SBIINB-T", "Thank you for registering.");
        check(BANKING, "HDFC Bank", "We have updated your personal details.");
        check(BANKING, SBI, "Your available balance is INR 8,234.50 Cr.");
        check(BANKING, ICICI, "Your credit card statement was sent to your email address.");
        check(BANKING, HDFC, "Your UPI AutoPay of INR 499 will be debited tomorrow. UPI Ref No 100234.");
        check(BANKING, HDFC, "Please complete your payment of Rs 500 by tomorrow.");
        check(BANKING, "VM-ALERTS", "Your EMI of Rs. 1600 will be auto-debited on Friday.");
        check(BANKING, "JD-ALERTS", "Your net banking password will expire in three days.");
        check(BANKING, "VM-ALERTS", "आपके खाते में उपलब्ध शेष राशि ५०० रुपये है।");
        check(TRANSACTIONS, "JD-UPIAPP-S", "You have sent Rs.320.00 to Ravi.");
        check(TRANSACTIONS, "JD-UPIAPP-S", "Received INR 350 from John.");
        check(TRANSACTIONS, HDFC, "Rs.1200 spent on your card. Get 5% cashback on your next payment.");
        check(TRANSACTIONS, ICICI, "A/C XX3110 Dr INR 1,000 via IMPS.");
        check(TRANSACTIONS, "TX-STORE", "Refund for order #1168 initiated");
        check(TRANSACTIONS, "VM-UPIAPP", "आपका भुगतान सफल हुआ।");
        check(PROMOTIONS, "JD-HDFCBK-P", "Personalised benefits are waiting for you.");
        check(PROMOTIONS, "VM-OUTLET", "Save 30% today!");
        check(PROMOTIONS, HDFC, "HDFC Bank is pleased to offer you a pre-approved personal loan. Apply now.");
        check(PROMOTIONS, HDFC, "Get an instant loan of Rs 3 lakh credited to your account. Apply now.");
        check(PROMOTIONS, SBI, "Get INR 200 cashback credited to your SBI account on your next purchase.");
        check(PROMOTIONS, STORE, "Order now with free delivery. Read our refund policy.");
        check(PROMOTIONS, "VM-ACME", "Get 10% cashback on every transaction via UPI.");
        check(PROMOTIONS, "AX-WIPRO-P", "Stay inspired. Discover our latest collections.");
        check(ALERTS, "VM-HRPORT-S", "Your job application has been withdrawn.");
        check(ALERTS, "VM-CAREER-S", "We are pleased to offer you the position of Senior Developer.");
        check(ALERTS, "JD-GOOGLE-S", "Your application is ready for review.");
        check(ALERTS, "VM-ALERTS-G", "Your certificate is now available for download.");
        check(ALERTS, "AD-TCSION-S", "The assessment link is now available in the candidate portal.");
        check(ALERTS, "VM-HRDEPT", "Your joining date at a new employer has changed.");
        check(ALERTS, "VM-UNIV", "Download the admit card for your entrance exam.");
        check(OTP, "AD-RETAIL-P", "Your OTP: 0551. Use code FIRST on your next purchase.");
        check(GENERAL, PERSON, "Meet me by the river bank after 4.");
        check(GENERAL, PERSON, "Can I borrow your power bank?");
        check(GENERAL, PERSON, "See you at the apple orchard.");
        check(GENERAL, PERSON, "I will call you at 8.");
        check(GENERAL, PERSON, "We sent a photo to Dad yesterday.");
        check(BANKING, HDFC, "Your credit card application has been approved.");
        check(BANKING, SBI, "Your loan application status has changed.");
        check(ALERTS, "JD-OFFICE", "Microsoft is offering you a position as a full-time engineer.");
        check(ALERTS, "VK-HRTEAM", "Dear candidate, please confirm your availability for the technical round.");
        check(TRANSACTIONS, STORE, "Your payment has been received. Thank you for shopping.");
        check(PROMOTIONS, "JM-SALE", "HDFC credit card holders, use coupon code SHOP for an extra discount.");
    }

    @org.junit.Test public void classifyExamples() {
        examples();
        if (!failures.isEmpty()) {
            for (String failure : failures) System.err.println(failure);
            throw new AssertionError(failures.size() + " of " + total + " classification cases failed");
        }
        System.out.println(total + " classification cases passed " + counts);
    }

    @org.junit.Test public void senderChoicesPreserveOtpAndRespectAutomatic() {
        org.junit.Assert.assertEquals(OTP,resolve(OTP,null,BANKING,false));
        org.junit.Assert.assertEquals(TRANSACTIONS,resolve(ALERTS,null,TRANSACTIONS,false));
        org.junit.Assert.assertEquals(ALERTS,resolve(ALERTS,null,IMPORTANT,false));
        org.junit.Assert.assertEquals(ORDERS,resolve(ORDERS,null,IMPORTANT,false));
        org.junit.Assert.assertEquals(ORDERS,resolve(GENERAL,null,ORDERS,false));
        org.junit.Assert.assertEquals(PROMOTIONS,resolve(PROMOTIONS,null,null,false));
        org.junit.Assert.assertEquals(BANKING,resolve(BANKING,null,null,false));
        org.junit.Assert.assertEquals(PERSONAL,resolve(ALERTS,null,null,true));
        org.junit.Assert.assertEquals(TRANSACTIONS,resolve(OTP,TRANSACTIONS,BANKING,true));
        org.junit.Assert.assertEquals(OTP,resolve(OTP,null,null,true));
    }
}
