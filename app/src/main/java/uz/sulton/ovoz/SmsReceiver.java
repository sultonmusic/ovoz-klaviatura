package uz.sulton.ovoz;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.provider.Telephony;
import android.telephony.SmsMessage;

/** Picks the verification code out of an incoming SMS; the text itself is not stored or sent anywhere. */
public class SmsReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(intent.getAction())) {
            return;
        }
        SmsMessage[] parts = Telephony.Sms.Intents.getMessagesFromIntent(intent);
        if (parts == null) {
            return;
        }
        StringBuilder body = new StringBuilder();
        for (SmsMessage m : parts) {
            if (m != null && m.getMessageBody() != null) {
                body.append(m.getMessageBody());
            }
        }
        String code = Codes.extract(body.toString());
        if (code != null) {
            new Handler(Looper.getMainLooper()).post(() -> Codes.offer(code));
        }
    }
}
