package app.prism.sms;

import static app.prism.sms.SmsPattern.*;
import static org.junit.Assert.*;
import java.util.Collections;
import org.junit.Test;

/** Synthetic fixtures only. Sender scoping is enforced by the caller. */
public class SmsPatternTest {
    private static int compare(String first,String second) {
        String a=signature(first), b=signature(second);
        assertFalse(a.isEmpty()); assertFalse(b.isEmpty());
        int result=score(a,b);
        assertEquals(result,score(b,a));
        return result;
    }
    private static void same(String first,String second) { assertEquals(100,compare(first,second)); }
    private static void different(String first,String second) { assertEquals(0,compare(first,second)); }
    private static void similar(String first,String second) {
        int result=compare(first,second);
        assertTrue(result>0 && result<100);
    }

    @Test public void amountsDatesAndIdsAreVariables() {
        same("Your membership reference 712345 has been recorded by the desk.",
             "YOUR  membership REF 890201\nwas recorded by the desk!");
        same("A/c XX4822 debited by INR 1,250.50 on 02-Jan-2026 at 10:11 AM. UPI REF A1906B.",
             "Account **0098 debited by ₹499 on 03/03/26 at 18:00. UPI reference Z8821X.");
        same("Your account XX901 credited Rs.500 from a123@upi via UPI at 13:30.",
             "Your account *777 credited INR1299 from vendor@other via UPI at 09:15.");
        same("Use OTP 012345 to verify your purchase at our store.",
             "Use OTP 999 000 to verify your purchase at our store.");
        same("Your order AB9123 shipped. Track https://store.example/in/orders/AB9123?ref=123",
             "Your order 72903 shipped! Track https://other.example/abc");
        same("आपके खाते में ₹१२३ जमा हुए। संदर्भ ९८७६५",
             "आपके खाते में ₹590 जमा हुए। संदर्भ 98766");
    }

    @Test public void varyingMerchantOrSmallWordingChanges() {
        similar("UPI payment of Rs 300 to Corner Cafe was successful.",
                "UPI payment of ₹800 to MegaMart was successful.");
        similar("Payment received from Asha via UPI. Ref 014224.",
                "Payment received from Dev Kumar via UPI. Ref 222003.");
        similar("Your parcel has been shipped from the central warehouse. Track it here.",
                "Your parcel was shipped from our warehouse. Track it here.");
        similar("An update about the membership application is available at the desk.",
                "An update about your membership application is now available at our desk.");
    }

    @Test public void longCommonFootersNeverOverrideADifferentAction() {
        String footer=" on account XX1234 at 13:25. View full details in the app or call your nearest branch.";
        different("INR 500 credited"+footer,"INR 500 debited"+footer);
        different("INR 500 debited"+footer,"INR 500 will be debited"+footer);
        different("INR 500 debited"+footer,"INR 500 to be debited"+footer);
        different("Card activated"+footer,"Card deactivated"+footer);
        different("Your payment was successful"+footer,"Your payment failed"+footer);
        different("Your payment was processed"+footer,"Your payment was not processed"+footer);
        different("Your refund initiated"+footer,"Your refund offer initiated"+footer);
        different("Refund processed"+footer,"Refund pending"+footer);
        different("Payment received"+footer,"Payment sent"+footer);
        different("Order confirmed"+footer,"Order cancelled"+footer);
        different("आपका भुगतान सफल हुआ"+footer,"आपका भुगतान विफल हुआ"+footer);
        different("Your appointment is scheduled for tomorrow.","Your bank statement is ready.");
        different("Your loan application is ready.","Your job application is ready.");
    }

    @Test public void tinyUnstructuredOrInvalidInputCannotTeachARule() {
        for (String body:new String[]{null,"", "  ", "₹ 12,300", "Hi!", "ok 42", "A1003",
                "https://example.in/foo", "OTP 123456", "XX2345, 05/06/26"}) {
            assertEquals("",signature(body));
        }
        assertEquals(0,score("",""));
        assertEquals(0,score(null,signature("Payment received from Neha.")));
        assertEquals(0,score("unknown","unknown"));
    }

    @Test public void signaturesAreBoundedAndOpaqueEvenForLongTemplates() {
        String sample="ConfidentialMerchant payment received from Neha for Rs.500, reference q5AB123456.";
        String value=signature(sample);
        assertEquals(value,signature(sample));
        assertTrue(value.matches("[A-Za-z0-9_-]+"));
        assertFalse(value.contains("ConfidentialMerchant"));
        assertFalse(value.contains("confidentialmerchant"));
        assertFalse(value.contains("123456"));
        String thirtyOne="payment received "+String.join(" ",Collections.nCopies(29,"notes"));
        assertTrue(signature(thirtyOne).length()<=1024);
        String longText=String.join(" ",Collections.nCopies(20,sample));
        assertTrue(signature(longText).length()<=1024);
        same(longText,longText.replace("500","992"));
        different(longText+" approved",longText+" rejected");
    }
}
