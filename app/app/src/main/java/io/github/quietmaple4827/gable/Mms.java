package io.github.quietmaple4827.gable;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Writes the "send this picture message" request that Android hands to the carrier (the MMS
 * encapsulation format, m-send-req). Android has no public class for it.
 */
final class Mms {
    static byte[] request(String id, List<String> to, String text, byte[] jpeg) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, 0x8C, 0x80);                 // message type: send request
        out.write(0x98);                        // transaction id
        string(out, id);
        write(out, 0x8D, 0x92);                 // version 1.2
        write(out, 0x89, 0x01, 0x81);           // from: the carrier fills in your number
        for (String number : to) {
            out.write(0x97);
            string(out, number.replaceAll("[^0-9+]", "") + "/TYPE=PLMN");
        }
        write(out, 0x84, 0xA3);                 // multipart/mixed
        boolean words = text != null && !text.isEmpty();
        number(out, (words ? 1 : 0) + (jpeg != null ? 1 : 0));
        if (jpeg != null) part(out, new byte[]{(byte) 0x9E}, "image.jpg", jpeg);
        if (words) {
            // text/plain; charset=utf-8
            part(out, new byte[]{0x03, (byte) 0x83, (byte) 0x81, (byte) 0xEA}, "text.txt",
                    text.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    private static void part(ByteArrayOutputStream out, byte[] type, String name, byte[] data) {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        head.write(type, 0, type.length);
        head.write(0x8E);                       // content location
        string(head, name);
        number(out, head.size());
        number(out, data.length);
        out.write(head.toByteArray(), 0, head.size());
        out.write(data, 0, data.length);
    }

    private static void write(ByteArrayOutputStream out, int... bytes) {
        for (int b : bytes) out.write(b);
    }

    private static void string(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.write(b, 0, b.length);
        out.write(0);
    }

    /** Seven bits a byte, highest first, the top bit saying more follows. */
    static void number(ByteArrayOutputStream out, int n) {
        int shift = 28;
        while (shift > 0 && (n >>> shift) == 0) shift -= 7;
        for (; shift > 0; shift -= 7) out.write(0x80 | (n >>> shift) & 0x7F);
        out.write(n & 0x7F);
    }
}
