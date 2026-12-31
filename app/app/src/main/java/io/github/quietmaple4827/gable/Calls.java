package io.github.quietmaple4827.gable;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;

/**
 * Gable makes no calls itself. It asks WhatsApp or Telegram to start one, through the entry each
 * adds to a phone contact, and otherwise opens the chat there.
 */
final class Calls {
    private static final String ITEM = "vnd.android.cursor.item/vnd.";

    /**
     * Starts the call straight away if the contact allows it. False if it can't; needs permission
     * to read contacts.
     */
    static boolean direct(Context context, String service, String id, String number, boolean video) {
        String mime = service.equals("WA")
                ? ITEM + "com.whatsapp." + (video ? "video.call" : "voip.call")
                : ITEM + "org.telegram.messenger%.android.call" + (video ? ".video" : "");
        try {
            String where = "mimetype LIKE ?";
            String[] args;
            String contact = number.isEmpty() ? null : contactId(context, number);
            if (contact != null) {
                where += " AND contact_id=?";
                args = new String[]{mime, contact};
            } else if (service.equals("WA")) {
                where += " AND data1=?";
                args = new String[]{mime, id};
            } else {
                return false;
            }
            try (Cursor c = context.getContentResolver().query(ContactsContract.Data.CONTENT_URI,
                    new String[]{"_id", "mimetype"}, where, args, null)) {
                if (c == null || !c.moveToFirst()) return false;
                Uri row = Uri.withAppendedPath(ContactsContract.Data.CONTENT_URI, c.getString(0));
                context.startActivity(new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(row, c.getString(1)));
                return true;
            }
        } catch (SecurityException | ActivityNotFoundException | IllegalArgumentException e) {
            return false;
        }
    }

    private static String contactId(Context context, String number) {
        Uri lookup = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(number));
        try (Cursor c = context.getContentResolver().query(lookup,
                new String[]{ContactsContract.PhoneLookup.CONTACT_ID}, null, null, null)) {
            return c != null && c.moveToFirst() ? c.getString(0) : null;
        }
    }

    /** Opens the chat in the service's own app, where the call button is one tap away. */
    static boolean openChat(Context context, String service, String id, String number) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        if (service.equals("WA")) {
            if (number.isEmpty()) return false;
            i.setData(Uri.parse("https://wa.me/" + number.replace("+", ""))).setPackage("com.whatsapp");
        } else {
            i.setData(Uri.parse(number.isEmpty() ? "tg://openmessage?user_id=" + id
                    : "tg://resolve?phone=" + number.replace("+", "")));
        }
        try {
            context.startActivity(i);
            return true;
        } catch (ActivityNotFoundException e) {
            return false;
        }
    }

    /** Fills in the phone's dialer; you press call there. */
    static boolean dial(Context context, String number) {
        try {
            context.startActivity(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)));
            return true;
        } catch (ActivityNotFoundException e) {
            return false;
        }
    }
}
