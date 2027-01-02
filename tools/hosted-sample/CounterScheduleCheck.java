package lk.dexlanka.erp.pos;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import lk.dexlanka.erp.platform.Store;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

/** Verify the daily triggers against business time, including leap day and year end. */
public class CounterScheduleCheck {
    public static void main(String[] args) throws Exception {
        for (String day : new String[]{"2026-12-31", "2027-01-02", "2028-02-29"}) {
            ZonedDateTime hour = ZonedDateTime.parse(day + "T23:00:00+05:30[Asia/Colombo]");
            check("closeDay", hour, hour.plusMinutes(59).plusSeconds(30));
            check("openDay", hour, hour.plusHours(1));
        }
    }

    private static void check(String method, ZonedDateTime from, ZonedDateTime expected) throws Exception {
        var timer = SampleCounters.class.getMethod(method).getAnnotation(Scheduled.class);
        if (!ZoneId.of(timer.zone()).equals(Store.BUSINESS_ZONE)) throw new AssertionError("Wrong time zone");
        var expression = CronExpression.parse(timer.cron());
        for (int i = 0; i < 3; i++) {
            from = expression.next(from);
            if (!expected.plusSeconds(i * 10L).equals(from)) throw new AssertionError(method + " " + from);
        }
        if (!expected.plusDays(1).equals(expression.next(from))) throw new AssertionError("Extra daily trigger");
        System.out.println(method + " " + expected + " and both retries OK");
    }
}
