package kr.screenmatch.lab;

import org.junit.Test;
import static org.junit.Assert.*;

public class ForegroundAppTrackerTest {
    private final ForegroundAppTracker tracker = new ForegroundAppTracker();
    private static final String CHROME = "com.android.chrome", SAMSUNG = "com.sec.android.app.sbrowser";
    @Test public void unknownOrUnsupportedAppCannotCapture() {
        assertEquals("",tracker.browser()); tracker.event(1,1,"com.example.other","A"); assertEquals("",tracker.browser());
    }
    @Test public void onlyExactBrowserPackagesAreEligible() {
        assertTrue(ForegroundAppTracker.isBrowser(CHROME)); assertTrue(ForegroundAppTracker.isBrowser(SAMSUNG));
        assertFalse(ForegroundAppTracker.isBrowser(CHROME + ".fake")); assertFalse(ForegroundAppTracker.isBrowser("kr.screenmatch.lab"));
    }
    @Test public void switchingFromChromeToSamsungChangesTarget() {
        tracker.event(1,1,CHROME,"A"); assertEquals(CHROME,tracker.browser());
        tracker.event(2,1,SAMSUNG,"B"); assertEquals(SAMSUNG,tracker.browser());
    }
    @Test public void pausedBrowserWithoutReplacementCannotCapture() {
        tracker.event(1,1,CHROME,"A"); tracker.event(2,2,CHROME,"A"); assertEquals("",tracker.browser());
    }
    @Test public void stoppedBrowserCannotCapture() {
        tracker.event(1,1,SAMSUNG,"A"); tracker.event(2,23,SAMSUNG,"A"); assertEquals("",tracker.browser());
    }
    @Test public void delayedStopOfOldActivityDoesNotEraseNewActivity() {
        tracker.event(1,1,CHROME,"A"); tracker.event(2,1,CHROME,"B"); tracker.event(3,23,CHROME,"A");
        assertEquals(CHROME,tracker.browser()); tracker.event(4,2,CHROME,"B"); assertEquals("",tracker.browser());
    }
    @Test public void oldEventsAndServiceEventsCannotOverrideForeground() {
        tracker.event(10,1,CHROME,"A"); tracker.event(9,1,"other","B"); tracker.event(11,19,"other","C");
        assertEquals(CHROME,tracker.browser());
    }
    @Test public void ownResultActivityPausesBrowserCapture() {
        tracker.event(1,1,CHROME,"A"); tracker.event(2,1,"kr.screenmatch.lab","MainActivity"); assertEquals("",tracker.browser());
        tracker.event(3,23,CHROME,"A"); assertEquals("",tracker.browser());
    }
}
