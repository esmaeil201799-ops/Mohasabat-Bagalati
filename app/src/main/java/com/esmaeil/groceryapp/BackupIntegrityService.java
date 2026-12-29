package com.esmaeil.groceryapp;

import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Validates the naming, JSON envelope and SHA-256 digest of exported backup bytes. */
public final class BackupIntegrityService {
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private BackupIntegrityService() {}

    public static Verification verifyJsonBackup(String fileName, byte[] contents,
                                                  String expectedSha256) {
        if (!isValidBackupName(fileName)) {
            throw new IllegalArgumentException("اسم ملف النسخة الاحتياطية غير صالح");
        }
        if (contents == null || contents.length == 0) {
            throw new IllegalArgumentException("ملف النسخة الاحتياطية فارغ");
        }
        if (expectedSha256 == null || !expectedSha256.matches("(?i)[0-9a-f]{64}")) {
            throw new IllegalArgumentException("بصمة SHA-256 المتوقعة غير صالحة");
        }
        String json = new String(contents, UTF_8).trim();
        if (json.length() < 2 || json.charAt(0) != '{'
                || json.charAt(json.length() - 1) != '}') {
            throw new IllegalArgumentException("محتوى النسخة لا يحمل غلاف JSON متوقعاً");
        }
        String actual = sha256(contents);
        if (!actual.equalsIgnoreCase(expectedSha256)) {
            throw new SecurityException("فشلت مطابقة بصمة النسخة الاحتياطية");
        }
        return new Verification(fileName, actual, contents.length);
    }

    public static boolean isValidBackupName(String fileName) {
        if (fileName == null || !fileName.matches(
                "mohasabat_bagalati_backup_\\d{4}-\\d{2}-\\d{2}\\.json")) {
            return false;
        }
        String date = fileName.substring("mohasabat_bagalati_backup_".length(),
                fileName.length() - ".json".length());
        SimpleDateFormat parser = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        parser.setLenient(false);
        try {
            Date parsed = parser.parse(date);
            return parsed != null && date.equals(parser.format(parsed));
        } catch (ParseException error) {
            return false;
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest) result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 غير متاح", impossible);
        }
    }

    public static final class Verification {
        public final String fileName;
        public final String sha256;
        public final int byteCount;

        private Verification(String fileName, String sha256, int byteCount) {
            this.fileName = fileName;
            this.sha256 = sha256;
            this.byteCount = byteCount;
        }
    }
}
