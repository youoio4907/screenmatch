package kr.screenmatch.lab;

import org.junit.Test;
import static org.junit.Assert.*;

public class NavigationGateTest {
    @Test public void nothingIsReadyBeforeLoadingFinishes() {
        NavigationGate gate = new NavigationGate();
        assertEquals(-1, gate.ready());
        gate.started("https://a.example/first");
        assertEquals(-1, gate.ready());
    }
    @Test public void pageIsInspectedOnlyOnceEvenWithDuplicateFinishedCallbacks() {
        NavigationGate gate = new NavigationGate();
        long id = gate.started("https://a.example/first");
        assertTrue(gate.finished("https://a.example/first", "https://a.example/first"));
        assertEquals(id, gate.ready());
        gate.inspected(id);
        gate.finished("https://a.example/first", "https://a.example/first");
        assertEquals(-1, gate.ready());
    }
    @Test public void staleFinishCannotSchedulePreviousPage() {
        NavigationGate gate = new NavigationGate();
        long first = gate.started("https://a.example/first");
        long second = gate.started("https://a.example/second");
        assertFalse(gate.finished("https://a.example/first", "https://a.example/second"));
        assertFalse(gate.isCurrent(first));
        assertEquals(-1, gate.ready());
        assertTrue(gate.finished("https://a.example/second", "https://a.example/second"));
        assertEquals(second, gate.ready());
    }
    @Test public void activeUrlMustMatchTheFinishedPage() {
        NavigationGate gate = new NavigationGate();
        gate.started("https://a.example/first");
        assertFalse(gate.finished("https://a.example/first", "https://b.example/"));
        assertEquals(-1, gate.ready());
    }
    @Test public void reloadOfSameUrlCreatesNewInspection() {
        NavigationGate gate = new NavigationGate();
        long first = gate.started("https://a.example/");
        gate.finished("https://a.example/", "https://a.example/"); gate.inspected(first);
        long reload = gate.started("https://a.example/");
        gate.finished("https://a.example/", "https://a.example/");
        assertNotEquals(first, reload); assertEquals(reload, gate.ready());
    }
    @Test public void fragmentOnlyChangesKeepTheSameDocumentIdentity() {
        assertEquals("https://a.example/page", NavigationGate.documentUrl("https://a.example/page#section"));
        assertNotEquals(NavigationGate.documentUrl("https://a.example/one"), NavigationGate.documentUrl("https://a.example/two"));
    }
    @Test public void finishingOldWorkDoesNotMarkNewPageAsInspected() {
        NavigationGate gate = new NavigationGate();
        long first = gate.started("https://a.example/one");
        gate.finished("https://a.example/one", "https://a.example/one");
        long second = gate.started("https://a.example/two");
        gate.finished("https://a.example/two", "https://a.example/two");
        gate.inspected(first);
        assertEquals(second, gate.ready());
    }
}
