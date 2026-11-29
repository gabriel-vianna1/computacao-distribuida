package br.pucminas.gadist.clock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.pucminas.gadist.tools.LogMerger;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClockAndLogTest {

    @Test
    void tickAdvancesByOne() {
        LamportClock c = new LamportClock();
        assertEquals(1, c.tick());
        assertEquals(2, c.tick());
    }

    @Test
    void receiveTakesMaxPlusOne() {
        LamportClock c = new LamportClock(5);
        assertEquals(11, c.receive(10));
        assertEquals(12, c.receive(3));
    }

    @Test
    void clockResumesAfterRestart(@TempDir Path dir) throws IOException {
        assertEquals(0, EventLog.lastLamport(dir, 1));
        try (EventLog log = new EventLog(dir, 1, 0)) {
            log.event(7, "A", "x");
            log.event(9, "B", "y");
        }
        assertEquals(9, EventLog.lastLamport(dir, 1));
    }

    @Test
    void lastLamportIgnoresLineTruncatedByCrash(@TempDir Path dir) throws IOException {
        try (EventLog log = new EventLog(dir, 1, 0)) {
            log.event(7, "A", "x");
        }
        Files.writeString(EventLog.file(dir, 1), "{\"lamport\":9,\"no", java.nio.file.StandardOpenOption.APPEND);
        assertEquals(7, EventLog.lastLamport(dir, 1));
    }

    @Test
    void mergerOrdersByLamportThenNodeEvenWhenWallClockDisagrees(@TempDir Path dir) throws IOException {
        // o nó 2 tem o relógio de parede 1 h atrasado
        try (EventLog n1 = new EventLog(dir, 1, 0); EventLog n2 = new EventLog(dir, 2, -3_600_000)) {
            n1.message(5, "MIGRATION_SEND", "gen 50", 2, 5);
            n2.message(6, "MIGRATION_RECV", "gen 50", 1, 5);
            n2.event(5, "NEW_BEST", "empate no Lamport: nó 1 vem antes");
        }
        LogMerger.Report r = LogMerger.merge(dir);
        List<String> types = r.timeline().stream().map(LogMerger.Event::type).toList();
        assertEquals(List.of("MIGRATION_SEND", "NEW_BEST", "MIGRATION_RECV"), types);
        assertEquals(1, r.migrationsChecked());
        assertEquals(0, r.causalViolations());
        assertEquals(0, r.missingSends());
        assertEquals(1, r.wallClockInversions());
    }

    @Test
    void mergerDetectsReceiveBeforeSend(@TempDir Path dir) throws IOException {
        try (EventLog n1 = new EventLog(dir, 1, 0); EventLog n2 = new EventLog(dir, 2, 0)) {
            n1.message(9, "MIGRATION_SEND", "gen 50", 2, 9);
            n2.message(3, "MIGRATION_RECV", "gen 50", 1, 9);
        }
        assertEquals(1, LogMerger.merge(dir).causalViolations());
        assertFalse(LogMerger.run(dir));
        assertTrue(Files.exists(dir.resolve("timeline.txt")));
    }
}
