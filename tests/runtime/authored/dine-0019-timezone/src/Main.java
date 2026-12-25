// SPDX-License-Identifier: MIT
import android.system.Os;
import android.system.OsConstants;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.text.DateFormatSymbols;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.Arrays;
import java.util.Base64;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Locale;
import java.util.SimpleTimeZone;
import java.util.TimeZone;

public class Main {
    static final int HOUR = 3600000;
    static final long DAY = 24L * HOUR;

    static int checks;
    static int failures;

    static void check(boolean ok, String what) {
        checks++;
        if (!ok && failures++ < 40) {
            System.out.println("FAILED: " + what);
        }
    }

    static void equal(Object expected, Object actual, String what) {
        check(expected == null ? actual == null : expected.equals(actual),
                what + ": " + actual + ", not " + expected);
    }

    static void done(String section) {
        System.out.println(section + (failures == 0 ? ": ok" : ": " + failures + " of " + checks + " failed"));
        checks = failures = 0;
    }

    static long utc(int year, int month, int day, int hour) {
        return java.time.LocalDateTime.of(year, month, day, hour, 0).toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
    }

    static TimeZone zone(String id) {
        return TimeZone.getTimeZone(id);
    }

    public static void main(String[] args) throws Exception {
        TimeZone.setDefault(zone("Asia/Kolkata"));
        offsets();
        moscow();
        customIds();
        availableIds();
        allIds();
        transitions();
        extremes();
        mutation();
        equality();
        serialization();
        androidStreams();
        defaultZone();
        names();
    }

    static void offsets() {
        long[] instants = {utc(2024, 1, 15, 12), utc(2024, 7, 15, 12), utc(2050, 1, 15, 12), utc(2050, 7, 15, 12)};
        String[] ids = {"America/New_York", "Europe/Madrid", "Asia/Kolkata", "Europe/Kyiv", "Europe/Kiev",
                "America/Mexico_City", "Europe/Moscow", "Australia/Lord_Howe", "GMT", "UTC"};
        for (String id : ids) {
            TimeZone zone = zone(id);
            StringBuilder line = new StringBuilder(zone.getID());
            for (long instant : instants) {
                line.append(' ').append(zone.getOffset(instant) / 60000);
                if (zone.inDaylightTime(new Date(instant))) {
                    line.append("dst");
                }
            }
            System.out.println(line + " raw " + zone.getRawOffset() / 60000 + " savings " + zone.getDSTSavings() / 60000
                    + (zone.useDaylightTime() ? " uses" : "") + (zone.observesDaylightTime() ? " observes" : ""));
        }
        // Mexico City had summer time until 2022
        equal(-5 * HOUR, zone("America/Mexico_City").getOffset(utc(2022, 7, 15, 12)), "Mexico City 2022");
        done("offsets");
    }

    // +4 h without daylight time from 2011 to 2014, +3 h since
    static void moscow() throws Exception {
        TimeZone moscow = zone("Europe/Moscow");
        long instant = utc(2012, 7, 15, 8);
        equal(4 * HOUR, moscow.getOffset(instant), "offset");
        equal(false, moscow.inDaylightTime(new Date(instant)), "daylight");
        for (Calendar calendar : new Calendar[] {new GregorianCalendar(moscow, Locale.US),
                Calendar.getJapaneseImperialInstance(moscow, Locale.US)}) {
            String name = calendar.getClass().getSimpleName();
            calendar.setTimeInMillis(instant);
            equal(12, calendar.get(Calendar.HOUR_OF_DAY), name + " hour");
            equal(4 * HOUR, calendar.get(Calendar.ZONE_OFFSET), name + " ZONE_OFFSET");
            equal(0, calendar.get(Calendar.DST_OFFSET), name + " DST_OFFSET");
            calendar.clear();
            calendar.setTimeInMillis(instant); // for the era
            calendar.set(name.startsWith("J") ? 24 : 2012, Calendar.JULY, 15, 12, 0, 0);
            equal(instant, calendar.getTimeInMillis(), name + " to time");
        }
        // roll reads the offsets through sun.util.calendar
        GregorianCalendar rolled = new GregorianCalendar(moscow, Locale.US);
        rolled.setTimeInMillis(instant);
        rolled.roll(Calendar.HOUR_OF_DAY, 1);
        equal(4 * HOUR, rolled.get(Calendar.ZONE_OFFSET), "rolled ZONE_OFFSET");
        equal(0, rolled.get(Calendar.DST_OFFSET), "rolled DST_OFFSET");

        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z XXX zzzz", Locale.US);
        format.setTimeZone(moscow);
        String text = "2012-07-15 12:00:00 +0400 +04:00 Moscow Standard Time";
        equal(text, format.format(new Date(instant)), "format");
        equal(instant, format.parse(text).getTime(), "parse");
        SimpleDateFormat local = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        local.setTimeZone(moscow);
        equal(instant, local.parse("2012-07-15 12:00:00").getTime(), "parse without a zone");

        TimeZone before = TimeZone.getDefault();
        TimeZone.setDefault(moscow);
        String date = new Date(instant).toString();
        TimeZone.setDefault(before);
        equal("Sun Jul 15 12:00:00 " + moscow.getDisplayName(false, TimeZone.SHORT, Locale.US) + " 2012", date, "Date");
        done("Moscow in 2012");
    }

    static void customIds() {
        String[][] rows = {
            {"GMT+5", "GMT+05:00", "300"}, {"GMT+0530", "GMT+05:30", "330"}, {"GMT-8:00", "GMT-08:00", "-480"},
            {"GMT+530", "GMT+05:30", "330"}, {"GMT-00:14", "GMT-00:14", "-14"}, {"GMT+23:59", "GMT+23:59", "1439"},
            {"GMT+0", "GMT+0", "0"}, {"GMT-0", "GMT-0", "0"}, {"GMT0", "GMT0", "0"}, {"GMT+00", "GMT+00:00", "0"},
            {"GMT+24", "GMT", "0"}, {"GMT+5:60", "GMT", "0"}, {"gmt+5", "GMT", "0"}, {"GMT+05:30:15", "GMT", "0"},
            {"GMT+5:3", "GMT", "0"}, {"GMT+", "GMT", "0"}, {"GMT5", "GMT", "0"}, {" GMT+5", "GMT", "0"},
            {"GMT+5\n", "GMT", "0"}, {"GMT+\u0665", "GMT", "0"}, {"UTC+5", "GMT", "0"},
            {"Etc/Unknown", "GMT", "0"}, {"europe/madrid", "GMT", "0"}, {"Europe/Madrid ", "GMT", "0"},
            {"Mars/Olympus", "GMT", "0"}, {"", "GMT", "0"}, {"utc", "GMT", "0"},
        };
        for (String[] row : rows) {
            TimeZone zone = zone(row[0]);
            equal(row[1], zone.getID(), "id of " + row[0]);
            equal(Integer.parseInt(row[2]) * 60000, zone.getRawOffset(), "raw offset of " + row[0]);
        }
        try {
            zone(null);
            check(false, "null is an id");
        } catch (NullPointerException expected) {
            checks++;
        }
        equal(SimpleTimeZone.class, zone("GMT").getClass(), "class of GMT");
        equal(SimpleTimeZone.class, zone("UTC").getClass(), "class of UTC");
        done("custom and unknown ids");
    }

    static void availableIds() {
        String[] ids = TimeZone.getAvailableIDs();
        check(ids.length > 500, "only " + ids.length + " ids");
        for (int i = 1; i < ids.length; i++) {
            check(ids[i - 1].compareTo(ids[i]) < 0, ids[i - 1] + " before " + ids[i]);
        }
        List<String> list = Arrays.asList(ids);
        check(!list.contains("Etc/Unknown"), "Etc/Unknown is listed");
        for (String id : new String[] {"GMT", "UTC", "Europe/Kyiv", "Europe/Kiev", "EST", "PST", "GMT+0", "US/Eastern"}) {
            check(list.contains(id), id + " isn't listed");
        }
        String first = ids[0];
        ids[0] = "changed";
        equal(first, TimeZone.getAvailableIDs()[0], "a new array");

        for (int raw : new int[] {0, HOUR, -5 * HOUR, 11 * HOUR / 2, 12345}) {
            StringBuilder expected = new StringBuilder();
            for (String id : TimeZone.getAvailableIDs()) {
                if (zone(id).getRawOffset() == raw) {
                    expected.append(id).append(' ');
                }
            }
            StringBuilder actual = new StringBuilder();
            for (String id : TimeZone.getAvailableIDs(raw)) {
                actual.append(id).append(' ');
            }
            equal(expected.toString(), actual.toString(), "ids at " + raw);
        }
        done("available ids");
    }

    static void allIds() {
        long start = utc(1900, 1, 1, 0);
        long step = (utc(2100, 1, 1, 0) - start) / 24;
        int n = 0;
        for (String id : TimeZone.getAvailableIDs()) {
            TimeZone zone = zone(id);
            android.icu.util.TimeZone icu = android.icu.util.TimeZone.getFrozenTimeZone(id);
            ZoneRules rules = ZoneId.of(id).getRules();
            boolean fixed = id.equals("EST") || id.equals("MST") || id.equals("HST");
            ZoneRules own = zone.toZoneId().getRules();
            check(id.equals("GMT") || !zone.getID().equals("GMT"), id + " is GMT");
            equal(id, zone.getID(), "id");
            equal(icu.getRawOffset(), zone.getRawOffset(), id + " raw offset");
            equal(icu.getDSTSavings(), zone.getDSTSavings(), id + " savings");
            equal(icu.useDaylightTime(), zone.useDaylightTime(), id + " uses daylight time");
            equal(icu.observesDaylightTime(), zone.observesDaylightTime(), id + " observes daylight time");
            // the samples move from id to id
            long offsetInStep = (n++ * 7919L * HOUR) % step;
            int[] parts = new int[2];
            for (int i = 0; i < 24; i++) {
                long instant = start + i * step + offsetInStep;
                int offset = zone.getOffset(instant);
                icu.getOffset(instant, false, parts);
                String what = id + " at " + instant;
                equal(parts[0] + parts[1], offset, what);
                equal(parts[1] != 0, zone.inDaylightTime(new Date(instant)), what + " daylight");
                Instant time = Instant.ofEpochMilli(instant);
                equal(rules.getOffset(time).getTotalSeconds() * 1000, offset, what + " in java.time");
                if (!fixed && own != rules) {
                    equal(own.getOffset(time).getTotalSeconds() * 1000, offset, what + " in toZoneId");
                }
                if (i % 6 == n % 6) {
                    fields(zone, instant, parts, what);
                }
            }
        }
        done("all ids");
    }

    /** Time to fields and back, and getOffset(int, ...) as ICU has it. */
    static void fields(TimeZone zone, long instant, int[] parts, String what) {
        GregorianCalendar calendar = new GregorianCalendar(zone, Locale.US);
        calendar.setTimeInMillis(instant);
        equal(parts[0], calendar.get(Calendar.ZONE_OFFSET), what + " ZONE_OFFSET");
        equal(parts[1], calendar.get(Calendar.DST_OFFSET), what + " DST_OFFSET");
        int[] f = new int[7];
        int[] names = {Calendar.YEAR, Calendar.MONTH, Calendar.DAY_OF_MONTH, Calendar.HOUR_OF_DAY, Calendar.MINUTE,
                Calendar.SECOND, Calendar.MILLISECOND};
        for (int i = 0; i < f.length; i++) {
            f[i] = calendar.get(names[i]);
        }
        int weekday = calendar.get(Calendar.DAY_OF_WEEK);
        GregorianCalendar back = new GregorianCalendar(zone, Locale.US);
        back.clear();
        back.set(f[0], f[1], f[2], f[3], f[4], f[5]);
        back.set(Calendar.MILLISECOND, f[6]);
        long time = back.getTimeInMillis();
        // where the clock repeats an hour, the later instant
        check(time == instant || (time > instant
                        && time + zone.getOffset(time) == instant + parts[0] + parts[1]),
                what + " comes back as " + time);
        int millis = ((f[3] * 60 + f[4]) * 60 + f[5]) * 1000 + f[6];
        if (zone.getClass() != SimpleTimeZone.class) {
            equal(android.icu.util.TimeZone.getFrozenTimeZone(zone.getID()).getOffset(1, f[0], f[1], f[2], weekday, millis),
                    zone.getOffset(GregorianCalendar.AD, f[0], f[1], f[2], weekday, millis), what + " from fields");
        }
    }

    // Around each change, among them many of the raw offset
    static void transitions() {
        int[] parts = new int[2];
        for (String id : new String[] {"Europe/Moscow", "Pacific/Apia", "Asia/Pyongyang", "America/Caracas",
                "Africa/Monrovia", "Europe/Dublin", "America/New_York"}) {
            TimeZone zone = zone(id);
            android.icu.util.TimeZone icu = android.icu.util.TimeZone.getFrozenTimeZone(id);
            TimeZone before = TimeZone.getDefault();
            TimeZone.setDefault(zone);
            for (ZoneOffsetTransition change : ZoneId.of(id).getRules().getTransitions()) {
                long instant = change.toEpochSecond() * 1000;
                for (long time : new long[] {instant - 5 * HOUR / 2, instant - 1, instant, instant + 5 * HOUR / 2}) {
                    icu.getOffset(time, false, parts);
                    equal(parts[0] + parts[1], zone.getOffset(time), id + " at " + time);
                    if (time >= utc(1900, 1, 1, 0)) {
                        fields(zone, time, parts, id + " at " + time);
                    }
                }
                if (change.isGap()) {
                    // a skipped time counts with the offset before the change
                    GregorianCalendar calendar = new GregorianCalendar(zone, Locale.US);
                    java.time.LocalDateTime gap = change.getDateTimeBefore();
                    calendar.clear();
                    calendar.set(gap.getYear(), gap.getMonthValue() - 1, gap.getDayOfMonth(), gap.getHour(),
                            gap.getMinute(), gap.getSecond());
                    if (gap.getYear() >= 1900) {
                        equal(instant, calendar.getTimeInMillis(), id + " gap at " + instant);
                    }
                }
                if (change.getDateTimeBefore().getYear() >= 1900) {
                    // Date and the Japanese calendar: the offset after the change for a skipped time too
                    long first = instant + 1000L * Math.min(change.getOffsetBefore().getTotalSeconds(),
                            change.getOffsetAfter().getTotalSeconds());
                    long local = first + Math.abs(change.getDuration().getSeconds()) / 2 * 1000;
                    later(zone, local, local - 1000L * change.getOffsetAfter().getTotalSeconds());
                }
            }
            TimeZone.setDefault(before);
        }
        // -10 h on its first day of summer time, +13 h now
        TimeZone before = TimeZone.getDefault();
        TimeZone.setDefault(zone("Pacific/Apia"));
        Date date = new Date(2010 - 1900, Calendar.SEPTEMBER, 26, 12, 0);
        TimeZone.setDefault(before);
        equal(utc(2010, 9, 26, 22), date.getTime(), "Date in Apia");

        TimeZone newYork = zone("America/New_York");
        TimeZone.setDefault(newYork);
        equal(1394346600000L, new Date(114, 2, 9, 2, 30).getTime(), "Date in a skipped hour");
        // the rules after the last listed change
        later(newYork, utc(2050, 3, 13, 2) + HOUR / 2, utc(2050, 3, 13, 6) + HOUR / 2);
        later(newYork, utc(2050, 11, 6, 1) + HOUR / 2, utc(2050, 11, 6, 6) + HOUR / 2);
        newYork.setRawOffset(-6 * HOUR);
        TimeZone.setDefault(newYork);
        later(newYork, utc(2024, 3, 10, 1) + HOUR / 2, utc(2024, 3, 10, 6) + HOUR / 2);
        TimeZone.setDefault(before);
        done("transitions");
    }

    /** What Date and the Japanese calendar make of a local time, given as if it were UTC, in the default zone. */
    static void later(TimeZone zone, long local, long expected) {
        GregorianCalendar fields = new GregorianCalendar(zone("UTC"), Locale.US);
        fields.setTimeInMillis(local);
        equal(expected, new Date(fields.get(Calendar.YEAR) - 1900, fields.get(Calendar.MONTH),
                fields.get(Calendar.DAY_OF_MONTH), fields.get(Calendar.HOUR_OF_DAY), fields.get(Calendar.MINUTE),
                fields.get(Calendar.SECOND)).getTime(), zone.getID() + " Date at " + local);
        Calendar japaneseFields = Calendar.getJapaneseImperialInstance(zone("UTC"), Locale.US);
        japaneseFields.setTimeInMillis(local);
        Calendar japanese = Calendar.getJapaneseImperialInstance(zone, Locale.US);
        japanese.clear();
        for (int field : new int[] {Calendar.ERA, Calendar.YEAR, Calendar.MONTH, Calendar.DAY_OF_MONTH,
                Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND}) {
            japanese.set(field, japaneseFields.get(field));
        }
        equal(expected, japanese.getTimeInMillis(), zone.getID() + " Japanese calendar at " + local);
    }

    static void extremes() {
        TimeZone zone = zone("America/New_York");
        for (long time : new long[] {Long.MIN_VALUE, Long.MAX_VALUE, utc(9999, 7, 1, 0), 400000L * 366 * DAY}) {
            int offset = zone.getOffset(time);
            check(offset == -4 * HOUR || offset == -5 * HOUR || time < 0, "offset at " + time);
            zone.inDaylightTime(new Date(time));
            GregorianCalendar calendar = new GregorianCalendar(zone, Locale.US);
            calendar.setTimeInMillis(time);
            calendar.get(Calendar.YEAR);
        }
        // Android's zones look at neither the weekday nor the length of the month
        equal(-5 * HOUR, zone.getOffset(GregorianCalendar.AD, 2024, Calendar.JANUARY, 15, 0, 0), "weekday 0");
        equal(-5 * HOUR, zone.getOffset(GregorianCalendar.AD, 2024, Calendar.FEBRUARY, 31, 1, 0), "February 31st");
        equal(-4 * HOUR, zone.getOffset(GregorianCalendar.AD, 2024, Calendar.JUNE, 30, 1, (int) DAY), "24:00");
        done("extremes");
    }

    static void mutation() {
        long january = utc(2024, 1, 15, 12);
        long july = utc(2024, 7, 15, 12);
        TimeZone zone = zone("America/New_York");
        zone.setID("Office");
        equal("Office", zone.getID(), "setID");
        equal("America/New_York", zone("America/New_York").getID(), "id after setID");
        zone.setRawOffset(-6 * HOUR);
        equal(-6 * HOUR, zone.getRawOffset(), "setRawOffset");
        equal(-6 * HOUR, zone.getOffset(january), "January");
        equal(-5 * HOUR, zone.getOffset(july), "July");
        equal(-6 * HOUR, zone.getOffset(utc(1985, 1, 15, 12)), "January 1985");
        equal(-5 * HOUR, zone("America/New_York").getRawOffset(), "raw offset after setRawOffset");
        equal(-5 * HOUR, zone("America/New_York").getOffset(january), "offset after setRawOffset");
        equal(-5 * HOUR, zone.getOffset(GregorianCalendar.AD, 2024, Calendar.JULY, 15, Calendar.MONDAY, 0), "July fields");

        // one hour behind New York, its clocks go from 01:00 to 02:00
        GregorianCalendar changeDay = new GregorianCalendar(zone, Locale.US);
        changeDay.clear();
        changeDay.set(2024, Calendar.MARCH, 10, 2, 30, 0);
        equal(utc(2024, 3, 10, 7) + HOUR / 2, changeDay.getTimeInMillis(), "after the moved change");

        // the whole history moves by the difference
        TimeZone moscow = zone("Europe/Moscow");
        moscow.setRawOffset(5 * HOUR);
        equal(6 * HOUR, moscow.getOffset(utc(2012, 7, 15, 8)), "Moscow in 2012");
        int[] parts = {6 * HOUR, 0};
        GregorianCalendar calendar = new GregorianCalendar(moscow, Locale.US);
        calendar.set(2012, Calendar.JULY, 15, 12, 0, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        equal(utc(2012, 7, 15, 6), calendar.getTimeInMillis(), "Moscow fields to time");
        equal(parts[0], calendar.get(Calendar.ZONE_OFFSET), "Moscow ZONE_OFFSET");

        for (String id : new String[] {"GMT", "UTC", "GMT+05:00"}) {
            zone(id).setRawOffset(HOUR);
            check(zone(id).getRawOffset() != HOUR, id + " changed");
        }
        done("mutable zones");
    }

    static void equality() {
        for (String id : new String[] {"America/New_York", "Europe/Madrid", "Asia/Kolkata", "Etc/GMT+5", "GMT", "GMT+05:00"}) {
            TimeZone zone = zone(id);
            TimeZone other = zone(id);
            check(zone != other, id + " is one object");
            equal(zone, other, id);
            equal(zone.hashCode(), other.hashCode(), id + " hash");
            equal(zone, zone.clone(), id + " clone");
            check(zone.toString().contains(id), id + " toString " + zone);
            other.setID("Other");
            check(!zone.equals(other), id + " after setID");
            check(zone.hasSameRules(other), id + " rules after setID");
            other = zone(id);
            other.setRawOffset(7 * HOUR);
            check(!zone.equals(other), id + " after setRawOffset");
            check(!zone.hasSameRules(other), id + " rules after setRawOffset");
            other.setRawOffset(zone.getRawOffset());
            equal(zone, other, id + " with its offset back");
        }
        check(!zone("America/New_York").equals(zone("Europe/Madrid")), "New York and Madrid");
        // a copy that ICU makes changes the hash of ICU's zone
        int hash = zone("Australia/Hobart").hashCode();
        android.icu.util.TimeZone.getTimeZone("Australia/Hobart");
        equal(hash, zone("Australia/Hobart").hashCode(), "hash after ICU's copy");
        check(!zone("America/New_York").hasSameRules(zone("Europe/Madrid")), "rules of New York and Madrid");
        check(!zone("Europe/Kiev").equals(zone("Europe/Kyiv")), "an alias equals its target");
        check(zone("Europe/Kiev").hasSameRules(zone("Europe/Kyiv")), "rules of an alias");
        check(!zone("Asia/Kolkata").hasSameRules(null), "rules of null");
        // without daylight time now only the raw offset counts
        check(zone("Asia/Kolkata").hasSameRules(zone("Asia/Colombo")), "rules of Kolkata and Colombo");
        check(!zone("Asia/Kolkata").hasSameRules(zone("Asia/Kathmandu")), "rules of Kolkata and Kathmandu");
        check(!zone("America/Denver").hasSameRules(zone("America/Phoenix")), "rules of Denver and Phoenix");
        check(!zone("America/Phoenix").hasSameRules(zone("America/Denver")), "rules of Phoenix and Denver");
        TimeZone office = zone("Asia/Kolkata");
        office.setID("Office");
        for (String id : new String[] {"Asia/Colombo", "Asia/Tokyo"}) {
            TimeZone same = zone(id);
            check(!same.equals(office), id + " before setID");
            same.setID("Office");
            same.setRawOffset(office.getRawOffset());
            equal(office, same, id + " made equal");
            equal(office.hashCode(), same.hashCode(), id + " made equal, hash");
        }
        TimeZone renamed = zone("Europe/Madrid");
        renamed.setID("America/New_York");
        check(!renamed.equals(zone("America/New_York")), "Madrid named New York");

        Calendar calendar = new GregorianCalendar(zone("Europe/Madrid"), Locale.US);
        equal(calendar, calendar.clone(), "calendar clone");
        equal(calendar.hashCode(), calendar.clone().hashCode(), "calendar clone hash");
        SimpleDateFormat format = new SimpleDateFormat("yyyy", Locale.US);
        format.setTimeZone(zone("Europe/Madrid"));
        equal(format, format.clone(), "format clone");
        done("equality");
    }

    @SuppressWarnings("unchecked")
    static <T> T copy(T object) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ObjectOutputStream out = new ObjectOutputStream(bytes);
        out.writeObject(object);
        out.close();
        return (T) new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject();
    }

    static void serialization() throws Exception {
        // For a class without an initializer the runtime writes a line with an address to stderr.
        FileDescriptor stderr = Os.dup(FileDescriptor.err);
        FileDescriptor nowhere = Os.open("/dev/null", OsConstants.O_WRONLY, 0);
        Os.dup2(nowhere, 2);
        try {
            copies();
        } finally {
            Os.dup2(stderr, 2);
            Os.close(stderr);
            Os.close(nowhere);
        }
        done("serialization");
    }

    static void copies() throws Exception {
        long july = utc(2024, 7, 15, 12);
        TimeZone changed = zone("America/New_York");
        changed.setID("Office");
        changed.setRawOffset(-6 * HOUR);
        for (TimeZone zone : new TimeZone[] {zone("America/New_York"), zone("Europe/Kiev"), zone("GMT"),
                zone("GMT+05:30"), changed}) {
            TimeZone copy = copy(zone);
            equal(zone, copy, zone.getID() + " copy");
            equal(zone.hashCode(), copy.hashCode(), zone.getID() + " copy hash");
            equal(zone.getOffset(july), copy.getOffset(july), zone.getID() + " copy in July");
            equal(zone.getOffset(0), copy.getOffset(0), zone.getID() + " copy in 1970");
        }
        Calendar calendar = new GregorianCalendar(zone("America/New_York"), Locale.US);
        calendar.setTimeInMillis(july);
        Calendar calendarCopy = copy(calendar);
        equal(calendar, calendarCopy, "calendar copy");
        calendarCopy.add(Calendar.MONTH, 6);
        equal(-5 * HOUR, calendarCopy.get(Calendar.ZONE_OFFSET) + calendarCopy.get(Calendar.DST_OFFSET), "calendar copy");
        SimpleDateFormat format = new SimpleDateFormat("HH:mm", Locale.US);
        format.setTimeZone(zone("America/New_York"));
        SimpleDateFormat formatCopy = copy(format);
        equal(format, formatCopy, "format copy");
        equal("08:00", formatCopy.format(new Date(july)), "format copy");
    }

    static Object read(byte[] stream) throws Exception {
        return new ObjectInputStream(new ByteArrayInputStream(stream)).readObject();
    }

    static byte[] bytes(String base64) {
        return Base64.getDecoder().decode(base64);
    }

    /** The stream of a zone with other offsets, which follow the id and mDstSavings. */
    static byte[] with(byte[] stream, String id, int earliestRaw, int raw) {
        byte[] result = stream.clone();
        int position = new String(stream, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf(id) + id.length() + 4;
        java.nio.ByteBuffer.wrap(result, position, 8).putInt(earliestRaw).putInt(raw);
        return result;
    }

    /** A zone named Office, written with the rules of one id and read with those of another, equally long one. */
    static TimeZone withRules(String id, Integer raw, String readId) throws Exception {
        TimeZone zone = zone(id);
        zone.setID("Office");
        if (raw != null) {
            zone.setRawOffset(raw);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new ObjectOutputStream(bytes).writeObject(zone);
        java.nio.charset.Charset latin1 = java.nio.charset.StandardCharsets.ISO_8859_1;
        return (TimeZone) read(new String(bytes.toByteArray(), latin1).replace(id, readId).getBytes(latin1));
    }

    static void invalid(byte[] stream, String what) throws Exception {
        try {
            check(false, what + ": " + read(stream));
        } catch (InvalidObjectException expected) {
            checks++;
        }
    }

    // The integrator wrote AndroidStreams with AOSP's class.
    static void androidStreams() {
        long january = utc(2025, 1, 15, 12);
        long july = utc(2025, 7, 15, 12);
        for (String row : new String[] {"newYork", "kolkata", "madridRaw2h", "almaty", "unknownId", "calendar", "format",
                "broken", "unknownRules", "laterRules"}) {
            try {
                androidStream(row, january, july);
            } catch (Exception e) {
                check(false, row + ": " + e);
            }
        }
        done("Android's streams");
    }

    static void androidStream(String row, long january, long july) throws Exception {
        if (row.equals("newYork")) {
            TimeZone zone = (TimeZone) read(bytes(AndroidStreams.NEW_YORK));
            equal("America/New_York", zone.getID(), "id");
            equal(-5 * HOUR, zone.getOffset(january), "New York in January");
            equal(-4 * HOUR, zone.getOffset(july), "New York in July");
            equal(zone("America/New_York"), zone, "New York");
            equal(zone, copy(zone), "New York written again");
        } else if (row.equals("kolkata")) {
            TimeZone zone = (TimeZone) read(bytes(AndroidStreams.KOLKATA));
            equal(11 * HOUR / 2, zone.getOffset(july), "Kolkata's offset");
            equal(zone("Asia/Kolkata"), zone, "Kolkata");
        } else if (row.equals("madridRaw2h")) {
            TimeZone zone = (TimeZone) read(bytes(AndroidStreams.MADRID_RAW2H));
            equal("Europe/Madrid", zone.getID(), "id");
            equal(2 * HOUR, zone.getOffset(january), "Madrid, moved, in January");
            equal(3 * HOUR, zone.getOffset(july), "Madrid, moved, in July");
            equal(zone, copy(zone), "Madrid written again");
        } else if (row.equals("almaty")) {
            byte[] stream = bytes(AndroidStreams.ALMATY_OLD_RULES);
            TimeZone zone = (TimeZone) read(stream);
            equal(5 * HOUR, zone.getOffset(january), "Almaty's offset");
            equal(zone("Asia/Almaty"), zone, "Almaty");
            // Android 11 and later: the earliest raw offset is that of the first type, local mean time
            byte[] later = with(stream, "Asia/Almaty", 18468000, 6 * HOUR);
            equal(zone("Asia/Almaty"), read(later), "Almaty of Android 11");
            TimeZone moved = (TimeZone) read(with(stream, "Asia/Almaty", 18468000, 7 * HOUR));
            equal(7 * HOUR, moved.getOffset(january), "Almaty of Android 11, moved");

            // a daylight type first, in the transitions and in the table
            int isDsts = new String(stream, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("Asia/Almaty") + 11 + 36;
            byte[] daylight = with(stream, "Asia/Almaty", 6 * HOUR, 6 * HOUR);
            daylight[isDsts + 1] = 1;
            equal(zone("Asia/Almaty"), read(daylight), "daylight time first, Android 10");
            daylight = with(stream, "Asia/Almaty", 5 * HOUR, 6 * HOUR);
            daylight[isDsts] = 1;
            daylight[daylight.length - 2] = 2;
            equal(zone("Asia/Almaty"), read(daylight), "daylight time first, Android 11");

            // no transitions
            byte[] none = Arrays.copyOf(stream, stream.length - 2);
            none[none.length - 1] = 0;
            equal(zone("Asia/Almaty"), read(with(none, "Asia/Almaty", 6 * HOUR, 6 * HOUR)), "no transitions");
            moved = (TimeZone) read(with(none, "Asia/Almaty", 6 * HOUR, 7 * HOUR));
            equal(7 * HOUR, moved.getOffset(january), "no transitions, moved");
        } else if (row.equals("unknownId")) {
            byte[] stream = bytes(AndroidStreams.UNKNOWN_ID);
            TimeZone zone = (TimeZone) read(stream);
            equal("Mars/Olympus", zone.getID(), "id");
            equal(20700000, zone.getRawOffset(), "raw offset of Mars");
            for (long time : new long[] {Long.MIN_VALUE, utc(1900, 1, 1, 0), 0, january, july, Long.MAX_VALUE}) {
                equal(20700000, zone.getOffset(time), "Mars at " + time);
            }
            equal(false, zone.useDaylightTime(), "Mars uses daylight time");
            equal(zone, copy(zone), "Mars written again");
        } else if (row.equals("calendar")) {
            GregorianCalendar calendar = (GregorianCalendar) read(bytes(AndroidStreams.CALENDAR_NEW_YORK));
            equal(1752582600000L, calendar.getTimeInMillis(), "calendar's time");
            equal(zone("America/New_York"), calendar.getTimeZone(), "calendar's zone");
            int[] expected = {2025, Calendar.JULY, 15, 8, 30, HOUR};
            int[] fields = {Calendar.YEAR, Calendar.MONTH, Calendar.DAY_OF_MONTH, Calendar.HOUR_OF_DAY, Calendar.MINUTE,
                    Calendar.DST_OFFSET};
            for (int i = 0; i < fields.length; i++) {
                equal(expected[i], calendar.get(fields[i]), "calendar's field " + fields[i]);
            }
        } else if (row.equals("format")) {
            SimpleDateFormat format = (SimpleDateFormat) read(bytes(AndroidStreams.FORMAT_MADRID));
            equal("2025-07-15 14:00 +0200", format.format(new Date(1752580800000L)), "format");
        } else if (row.equals("unknownRules")) {
            // our own streams under later data, played by another id for the rules
            TimeZone zone = withRules("America/New_York", null, "America/New_Yorc");
            equal("Office", zone.getID(), "id with unknown rules");
            equal(-5 * HOUR, zone.getOffset(january), "unknown rules in January");
            equal(-5 * HOUR, zone.getOffset(july), "unknown rules in July");
            equal(zone, copy(zone), "unknown rules written again");
            zone = withRules("America/New_York", -6 * HOUR, "America/New_Yorc");
            equal(-6 * HOUR, zone.getOffset(july), "unknown rules, moved");
        } else if (row.equals("laterRules")) {
            equal(7 * HOUR, withRules("Asia/Almaty", 7 * HOUR, "Asia/Manila").getOffset(july), "+7 set over +5, now +8");
            equal(8 * HOUR, withRules("Asia/Almaty", null, "Asia/Manila").getOffset(july), "+5, now +8");
        } else {
            byte[] type = bytes(AndroidStreams.ALMATY_OLD_RULES);
            type[type.length - 1] = 9;
            invalid(type, "a type without an offset");
            type[type.length - 1] = -1;
            invalid(type, "type 255");

            // null for the id, and one handle less for the class of the last array
            byte[] stream = bytes(AndroidStreams.ALMATY_OLD_RULES);
            int id = new String(stream, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("Asia/Almaty");
            byte[] noId = new byte[stream.length - 13];
            System.arraycopy(stream, 0, noId, 0, id - 3);
            noId[id - 3] = 'p';
            System.arraycopy(stream, id + 11, noId, id - 2, stream.length - id - 11);
            noId[noId.length - 7]--;
            invalid(noId, "a null id");

            byte[] noTypes = Arrays.copyOf(stream, stream.length - 11);
            noTypes[noTypes.length - 1] = 'p';
            invalid(noTypes, "null for the types");
            // the length of mIsDsts comes 32 bytes after the id
            byte[] shorter = new byte[stream.length - 1];
            int length = id + 11 + 32;
            System.arraycopy(stream, 0, shorter, 0, length + 4);
            System.arraycopy(stream, length + 5, shorter, length + 4, stream.length - length - 5);
            shorter[length + 3]--;
            invalid(shorter, "arrays of two lengths");

            for (int raw : new int[] {Integer.MIN_VALUE, Integer.MAX_VALUE}) {
                TimeZone zone = (TimeZone) read(with(stream, "Asia/Almaty", raw, raw));
                equal(raw, zone.getRawOffset(), "a raw offset without sense");
                for (long time : new long[] {Long.MIN_VALUE, 0, july, Long.MAX_VALUE}) {
                    zone.getOffset(time);
                }
                zone.getOffset(GregorianCalendar.AD, 2025, Calendar.JULY, 15, Calendar.TUESDAY, 0);
            }
        }
    }

    static void defaultZone() {
        TimeZone madrid = zone("Europe/Madrid");
        TimeZone.setDefault(madrid);
        equal("Europe/Madrid", android.icu.util.TimeZone.getDefault().getID(), "ICU's default");
        equal("Europe/Madrid", ZoneId.systemDefault().getId(), "java.time's default");
        madrid.setID("Changed");
        madrid.setRawOffset(0);
        equal(zone("Europe/Madrid"), TimeZone.getDefault(), "default after a change of the argument");
        TimeZone.getDefault().setRawOffset(0);
        equal(zone("Europe/Madrid"), TimeZone.getDefault(), "default after a change of the answer");
        check(Calendar.getInstance().getTimeZone().equals(zone("Europe/Madrid")), "calendar's zone");
        TimeZone.setDefault(zone("Europe/Kiev"));
        equal("Europe/Kiev", android.icu.util.TimeZone.getDefault().getID(), "ICU's default, an alias");
        equal("Europe/Kiev", ZoneId.systemDefault().getId(), "java.time's default, an alias");
        TimeZone.setDefault(null);
        equal(TimeZone.getDefault().getID(), android.icu.util.TimeZone.getDefault().getID(), "ICU's default of the host");
        ZoneId.systemDefault();
        TimeZone.setDefault(zone("Asia/Kolkata"));
        done("default zone");
    }

    static void names() {
        TimeZone newYork = zone("America/New_York");
        equal("Eastern Standard Time", newYork.getDisplayName(Locale.US), "New York");
        equal("EDT", newYork.getDisplayName(true, TimeZone.SHORT, Locale.US), "New York, short");
        equal("Central European Summer Time",
                zone("Europe/Madrid").getDisplayName(true, TimeZone.LONG, Locale.US), "Madrid");
        equal("GMT-05:00", zone("Etc/GMT+5").getDisplayName(Locale.US), "a zone without a name");
        equal("GMT+05:30", zone("GMT+05:30").getDisplayName(Locale.US), "a custom zone");

        String[][] strings = DateFormatSymbols.getInstance(Locale.US).getZoneStrings();
        String[] ids = TimeZone.getAvailableIDs();
        equal(ids.length, strings.length, "rows of getZoneStrings");
        for (int i = 0; i < strings.length; i++) {
            equal(ids[i], strings[i][0], "row " + i);
            check(!Arrays.asList(strings[i]).contains(null), ids[i] + " has no name");
        }
        equal("[America/New_York, Eastern Standard Time, EST, Eastern Daylight Time, EDT]",
                Arrays.toString(strings[Arrays.binarySearch(ids, "America/New_York")]), "New York's row");
        equal("Eastern Daylight Time",
                libcore.icu.TimeZoneNames.getDisplayName(strings, "America/New_York", true, TimeZone.LONG), "by id");

        List<String> american = Arrays.asList(libcore.icu.TimeZoneNames.forLocale(Locale.US));
        check(american.contains("America/New_York") && american.contains("Pacific/Honolulu"), "US ids " + american);
        check(!american.contains("America/Toronto"), "US ids " + american);
        equal("[Asia/Seoul]", Arrays.toString(libcore.icu.TimeZoneNames.forLocale(Locale.KOREA)), "Korea's ids");
        for (Locale none : new Locale[] {Locale.ENGLISH, Locale.ROOT, new Locale("en", "001"), new Locale("en", "XX")}) {
            equal(0, libcore.icu.TimeZoneNames.forLocale(none).length, "ids of " + none);
        }
        done("names");
    }
}
