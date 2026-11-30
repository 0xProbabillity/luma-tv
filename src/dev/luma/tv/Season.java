package dev.luma.tv;

import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.Set;

/** Christmas mode's calendar: the season, the line under the greeting and when Automatic turns to winter
 *  pictures. Plain Java, so every date can be checked off the TV. */
final class Season {
    private Season() {}

    /** What Home waits for (Settings → Celebrate). */
    static final int AUTOMATIC = 0, DECEMBER = 1, JANUARY = 2, NEW_YEAR = 3;
    static final String[] CHOICES = {"Automatic", "Christmas on December 25", "Christmas on January 7", "New Year"};
    static final String[] SHORT = {"Automatic", "December 25", "January 7", "New Year"};

    /** Time zones of countries that keep Christmas on January 7 (Russia, Belarus, Serbia, Georgia, Moldova,
     *  Kazakhstan, Kyrgyzstan, Egypt, Ethiopia): Automatic counts down to the New Year there and wishes a merry
     *  Christmas on the 7th. */
    private static final Set<String> JANUARY_ZONES = new HashSet<>(Arrays.asList("Europe/Moscow", "Europe/Kaliningrad", "Europe/Samara",
        "Europe/Volgograd", "Europe/Kirov", "Europe/Astrakhan", "Europe/Saratov", "Europe/Ulyanovsk", "Europe/Simferopol", "Asia/Yekaterinburg", "Asia/Omsk",
        "Asia/Novosibirsk", "Asia/Barnaul", "Asia/Tomsk", "Asia/Novokuznetsk", "Asia/Krasnoyarsk", "Asia/Irkutsk", "Asia/Chita", "Asia/Yakutsk",
        "Asia/Khandyga", "Asia/Vladivostok", "Asia/Ust-Nera", "Asia/Magadan", "Asia/Sakhalin", "Asia/Srednekolymsk", "Asia/Kamchatka", "Asia/Anadyr",
        "Europe/Minsk", "Europe/Belgrade", "Asia/Tbilisi", "Europe/Chisinau", "Asia/Almaty", "Asia/Qostanay", "Asia/Aqtobe", "Asia/Aqtau", "Asia/Atyrau",
        "Asia/Oral", "Asia/Qyzylorda", "Asia/Bishkek", "Africa/Cairo", "Africa/Addis_Ababa"));

    static boolean januaryZone(String zone) { return JANUARY_ZONES.contains(zone); }

    /** The choice with Automatic resolved by the time zone: DECEMBER, JANUARY or NEW_YEAR. */
    static int resolve(int choice, String zone) {
        if (choice == DECEMBER || choice == JANUARY || choice == NEW_YEAR) return choice;
        return januaryZone(zone) ? JANUARY : DECEMBER;
    }

    /** The holiday season: mid-November, when Advent calendars come out, to January 7, Christmas in the Orthodox
     *  calendar. Christmas mode rests in between and wakes by itself the next winter. */
    static boolean inSeason(Calendar c) {
        int m = c.get(Calendar.MONTH), d = c.get(Calendar.DAY_OF_MONTH);
        return m == Calendar.NOVEMBER && d >= 15 || m == Calendar.DECEMBER || m == Calendar.JANUARY && d <= 7;
    }

    /** After Christmas, Automatic turns from trees and markets to winter and New Year pictures. The pictures follow
     *  the Christmas the TV keeps: the tree stays up until the 7th where Christmas is in January, and with
     *  New Year chosen, the time zone decides as before. */
    static boolean afterChristmas(Calendar c, int choice, String zone) {
        if (!inSeason(c)) return true;
        int kept = choice == NEW_YEAR ? resolve(AUTOMATIC, zone) : resolve(choice, zone);
        if (kept == JANUARY) return false;
        int m = c.get(Calendar.MONTH), d = c.get(Calendar.DAY_OF_MONTH);
        return m == Calendar.JANUARY || m == Calendar.DECEMBER && d >= 26;
    }

    /** The line under the greeting while Christmas mode is on: a wish on the day itself, else a countdown to the
     *  next day Home waits for (from the moment the mode is on, however far away it is). Quiet between the New
     *  Year and January 7 where Christmas came in December. */
    static String line(Calendar now, int choice, String zone) {
        int kind = resolve(choice, zone);
        boolean january = kind == JANUARY;
        int month = now.get(Calendar.MONTH), day = now.get(Calendar.DAY_OF_MONTH);
        if (month == Calendar.JANUARY && day == 1) return L.t("Happy New Year");
        if (month == Calendar.DECEMBER && day == 31) return L.t("New Year's Eve");
        if (january && month == Calendar.JANUARY && day == 6) return L.t("Christmas Eve");
        if (january && month == Calendar.JANUARY && day == 7) return L.t("Merry Christmas");
        if (kind == DECEMBER && month == Calendar.DECEMBER && day == 24) return L.t("Christmas Eve");
        if (kind == DECEMBER && month == Calendar.DECEMBER && day == 25) return L.t("Merry Christmas");
        if (month == Calendar.JANUARY && day <= 7 && !january) return null;   // the holidays are on

        Calendar today = (Calendar) now.clone();
        today.set(Calendar.HOUR_OF_DAY, 0); today.set(Calendar.MINUTE, 0); today.set(Calendar.SECOND, 0); today.set(Calendar.MILLISECOND, 0);
        Calendar target = (Calendar) today.clone();
        boolean christmas;
        if (january && month == Calendar.JANUARY && day < 7) {            // between the New Year and Christmas
            christmas = true; target.set(Calendar.DAY_OF_MONTH, 7);
        } else if (kind == DECEMBER && (month < Calendar.DECEMBER || day < 25)) {
            christmas = true; target.set(Calendar.MONTH, Calendar.DECEMBER); target.set(Calendar.DAY_OF_MONTH, 25);
        } else {
            christmas = false; target.add(Calendar.YEAR, 1); target.set(Calendar.MONTH, Calendar.JANUARY); target.set(Calendar.DAY_OF_MONTH, 1);
        }
        long days = Math.round((target.getTimeInMillis() - today.getTimeInMillis()) / 86400000.0);
        return christmas ? L.p(days, "1 day until Christmas", "{0} days until Christmas") : L.p(days, "1 day until the New Year", "{0} days until the New Year");
    }

    /** What the Celebrate row explains for a choice: two short lines at most, so today's line fits below. */
    static String about(int choice, String zone) {
        switch (choice) {
            case DECEMBER: return "Christmas on December 25, then the New Year.";
            case JANUARY: return "The New Year, then Christmas on January 7.";
            case NEW_YEAR: return "Just the New Year, with no Christmas greetings.";
            default: return januaryZone(zone) ? "The New Year, then Christmas on January 7, as in your time zone."
                : "Christmas on December 25, as in your time zone, then the New Year.";
        }
    }
}
