// SPDX-License-Identifier: MIT
package libcore.util;

import android.icu.impl.Grego;
import android.icu.impl.OlsonTimeZone;
import android.icu.impl.ZoneMeta;
import android.icu.util.BasicTimeZone;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamField;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.TimeZone;

/**
 * A {@link TimeZone} with the rules of a zone in ICU4J's data, as {@code java.time} and
 * {@code android.icu} have them.
 *
 * @hide
 */
public final class ZoneInfo extends TimeZone {
    /** AOSP's, so that the zones that an Android device wrote can be read. */
    private static final long serialVersionUID = -4598738130123921552L;

    /** This class writes the first three, AOSP's all but the first two. */
    private static final ObjectStreamField[] serialPersistentFields = {
        new ObjectStreamField("rulesId", String.class),
        new ObjectStreamField("rawOffsetSet", boolean.class),
        new ObjectStreamField("mRawOffset", int.class),
        new ObjectStreamField("mEarliestRawOffset", int.class),
        new ObjectStreamField("mTypes", byte[].class),
        new ObjectStreamField("mOffsets", int[].class),
        new ObjectStreamField("mIsDsts", byte[].class),
    };

    private static final String UNKNOWN_ID = "Etc/Unknown";
    private static final int CACHE_SIZE = 8;

    private static final BasicLruCache<String, ZoneInfo> cache =
            new BasicLruCache<String, ZoneInfo>(CACHE_SIZE) {
        @Override protected ZoneInfo create(String id) {
            // ICU's own cache would keep every unknown id it was asked for.
            if (id.equals(UNKNOWN_ID) || ZoneMeta.openOlsonResource(null, id) == null) {
                return null;
            }
            OlsonTimeZone rules = ZoneMeta.getSystemTimeZone(id);
            return rules != null ? new ZoneInfo(rules) : null;
        }
    };

    /** The id of {@link #rules}, which {@link #setID} doesn't change. */
    private String rulesId;
    /** What {@link #setRawOffset} added to every offset of the rules, in milliseconds. */
    private int shift;
    /** Frozen, and shared with ICU and every zone of these rules. */
    private OlsonTimeZone rules;

    private ZoneInfo(OlsonTimeZone rules) {
        this.rules = rules;
        rulesId = rules.getID();
        setID(rulesId);
    }

    /** A new zone for an id of ICU's data, or null for any other id. */
    public static ZoneInfo forId(String id) {
        ZoneInfo zone = cache.get(id);
        return zone != null ? (ZoneInfo) zone.clone() : null;
    }

    /**
     * Writes the raw offset and the daylight saving at an instant to offsets, and returns their sum.
     */
    public int getOffsetsByUtcTime(long utcMillis, int[] offsets) {
        return getOffsets(utcMillis, false, offsets);
    }

    /**
     * As {@link #getOffsetsByUtcTime}, for a local time given as if it were UTC. A time that the
     * clock skips has the offsets before the change, one that it repeats those after it.
     */
    public int getOffsetsByWallTime(long wallMillis, int[] offsets) {
        return getOffsets(wallMillis - shift, true, offsets);
    }

    /** As {@link #getOffsetsByWallTime}, but a time that the clock skips has the offsets after the change. */
    public int getLaterOffsetsByWallTime(long wallMillis, int[] offsets) {
        rules.getOffsetFromLocal(wallMillis - shift, BasicTimeZone.LOCAL_LATTER, BasicTimeZone.LOCAL_LATTER,
                offsets);
        offsets[0] += shift;
        return offsets[0] + offsets[1];
    }

    private int getOffsets(long millis, boolean local, int[] offsets) {
        rules.getOffset(millis, local, offsets);
        offsets[0] += shift;
        return offsets[0] + offsets[1];
    }

    @Override public int getOffset(long date) {
        return getOffsets(date, false, new int[2]);
    }

    @Override public int getOffset(int era, int year, int month, int day, int dayOfWeek, int millis) {
        if (month < Calendar.JANUARY || month > Calendar.DECEMBER) {
            throw new IllegalArgumentException("Bad month " + month);
        }
        // OlsonTimeZone takes a BC year this way, and rejects a day or weekday that doesn't fit.
        long day0 = Grego.fieldsToDay(era == GregorianCalendar.BC ? -year : year, month, 1);
        long local = (day0 + day - 1) * Grego.MILLIS_PER_DAY + millis - shift;
        int[] fields = Grego.timeToFields(local, null);
        return shift + rules.getOffset(
                GregorianCalendar.AD, fields[0], fields[1], fields[2], fields[3], fields[5]);
    }

    @Override public int getRawOffset() {
        return rules.getRawOffset() + shift;
    }

    @Override public void setRawOffset(int offsetMillis) {
        shift = offsetMillis - rules.getRawOffset();
    }

    @Override public int getDSTSavings() {
        return rules.getDSTSavings();
    }

    @Override public boolean useDaylightTime() {
        return rules.useDaylightTime();
    }

    @Override public boolean observesDaylightTime() {
        return rules.observesDaylightTime();
    }

    @Override public boolean inDaylightTime(Date date) {
        return rules.inDaylightTime(date);
    }

    @Override public boolean hasSameRules(TimeZone other) {
        if (!(other instanceof ZoneInfo)) {
            return false;
        }
        ZoneInfo that = (ZoneInfo) other;
        if (shift == that.shift && (rules == that.rules || rules.hasSameRules(that.rules))) {
            return true;
        }
        // As on Android, the past doesn't count for zones without daylight time.
        return !useDaylightTime() && !that.useDaylightTime() && getRawOffset() == that.getRawOffset();
    }

    @Override public boolean equals(Object object) {
        return object instanceof ZoneInfo && getID().equals(((ZoneInfo) object).getID())
                && hasSameRules((ZoneInfo) object);
    }

    @Override public int hashCode() {
        // Equal zones can differ in rules and shift, and a raw offset changes with time.
        return getID().hashCode();
    }

    @Override public String toString() {
        return getClass().getName() + "[id=\"" + getID() + "\",rules=\"" + rulesId
                + "\",rawOffset=" + getRawOffset() + ",dstSavings=" + getDSTSavings() + "]";
    }

    private void writeObject(ObjectOutputStream out) throws IOException {
        ObjectOutputStream.PutField fields = out.putFields();
        fields.put("rulesId", rulesId);
        fields.put("rawOffsetSet", shift != 0);
        fields.put("mRawOffset", getRawOffset());
        out.writeFields();
    }

    /** The rules are today's ones. The raw offset of the stream counts if an app set it or the id is unknown. */
    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
        ObjectInputStream.GetField fields = in.readFields();
        String id = getID();
        if (id == null) {
            throw new InvalidObjectException("No id");
        }
        Object writtenId = fields.get("rulesId", null);
        boolean fromAndroid = !(writtenId instanceof String);
        ZoneInfo known = cache.get(fromAndroid ? id : (String) writtenId);
        ZoneInfo base = known != null ? known : cache.get("GMT");
        rulesId = base.rulesId;
        rules = base.rules;
        int rawOffset = fields.get("mRawOffset", 0);
        if (known == null || (fromAndroid ? wasRawOffsetSet(rawOffset, fields)
                : fields.get("rawOffsetSet", false))) {
            setRawOffset(rawOffset);
        }
    }

    /**
     * Whether an app set the raw offset of AOSP's zone. It is relative to the zone's own one that
     * AOSP's constructor stores mOffsets, but not mEarliestRawOffset, which is the offset of a standard
     * type: the first transition's until Android 10, the first in the table since Android 11.
     */
    private static boolean wasRawOffsetSet(int rawOffset, ObjectInputStream.GetField fields)
            throws IOException {
        Object types = fields.get("mTypes", null);
        Object offsets = fields.get("mOffsets", null);
        Object isDsts = fields.get("mIsDsts", null);
        if (!(types instanceof byte[]) || !(offsets instanceof int[]) || !(isDsts instanceof byte[])
                || ((int[]) offsets).length != ((byte[]) isDsts).length) {
            throw new InvalidObjectException("Broken offsets");
        }
        int inTransitions = 0;
        for (int i = ((byte[]) types).length - 1; i >= 0; i--) {
            int type = ((byte[]) types)[i] & 0xff;
            if (type >= ((int[]) offsets).length) {
                throw new InvalidObjectException("No offset " + type);
            }
            if (((byte[]) isDsts)[type] == 0) {
                inTransitions = ((int[]) offsets)[type];
            }
        }
        int inTable = 0;
        for (int type = ((int[]) offsets).length - 1; type >= 0; type--) {
            if (((byte[]) isDsts)[type] == 0) {
                inTable = ((int[]) offsets)[type];
            }
        }
        int earliest = fields.get("mEarliestRawOffset", 0);
        return rawOffset != earliest - inTransitions * 1000 && rawOffset != earliest - inTable * 1000;
    }
}
