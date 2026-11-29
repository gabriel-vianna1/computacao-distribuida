package br.pucminas.gadist.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.pucminas.gadist.clock.EventLog;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PerfReportTest {

    /** Monta uma execução falsa: berlin52 (ótimo 7542), job de 10 s. */
    private static void fakeRun(Path root, String name, long[][] bests, long finalCost, int... gensPerIsland)
            throws IOException {
        Path dir = root.resolve(name);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("cluster.properties"), "nodes=1@127.0.0.1:1\ninstance=berlin52\n");
        long t0 = 1_000_000;
        // O EventLog usa o relógio de parede real; aqui as linhas são escritas com tempos controlados.
        StringBuilder lines = new StringBuilder();
        long lamport = 1;
        lines.append(line(lamport++, "JOB_START", "job", t0));
        for (long[] b : bests) {
            lines.append(line(lamport++, "GLOBAL_BEST", "custo " + b[1] + " no 1", t0 + b[0]));
        }
        for (int g : gensPerIsland) {
            lines.append(line(lamport++, "ISLAND_STOP", "job custo 1 gen " + g, t0 + 10_000));
        }
        lines.append(line(lamport, "JOB_END", "job custo " + finalCost + " geracoes 9 motivo x", t0 + 10_000));
        Files.writeString(EventLog.file(dir, 1), lines.toString());
    }

    private static String line(long lamport, String type, String detail, long wall) {
        return "{\"lamport\":" + lamport + ",\"node\":1,\"type\":\"" + type + "\",\"detail\":\"" + detail
                + "\",\"wallMs\":" + wall + "}\n";
    }

    @Test
    void computesGapThroughputAndTimeToTarget(@TempDir Path root) throws IOException {
        // 8296 = gap 9,997% (abaixo de 10%), 7919 = gap 4,999%
        fakeRun(root, "n1-s1", new long[][] {{1000, 9000}, {4000, 8296}}, 8296, 1000);
        fakeRun(root, "n4-s1", new long[][] {{1000, 8296}, {2000, 7919}}, 7919, 1000, 1000, 1000, 1000);
        fakeRun(root, "lixo", new long[][] {}, 1);

        List<PerfReport.Run> runs = PerfReport.load(root);
        assertEquals(2, runs.size());
        PerfReport.Run one = runs.get(0);
        assertEquals(1, one.nodes());
        assertEquals(0.10, one.gap(), 1e-3);
        assertEquals(100.0, one.generationsPerSecond(), 1e-9);
        assertEquals(4.0, one.secondsToTarget()[0], 1e-9);
        assertTrue(Double.isNaN(one.secondsToTarget()[2]));
        PerfReport.Run four = runs.get(1);
        assertEquals(400.0, four.generationsPerSecond(), 1e-9);
        assertEquals(1.0, four.secondsToTarget()[0], 1e-9);
        assertEquals(2.0, four.secondsToTarget()[2], 1e-9);

        String md = PerfReport.run(root);
        assertTrue(md.contains("| 4 | 1 |"), md);
        assertTrue(md.contains("speedup 4x"), md); // 4 s com 1 nó contra 1 s com 4 nós, alvo 10%
        assertTrue(md.contains("não atingiu (0/1)"), md);
        assertEquals("1,1,8296,9.997,10.00,1000,100.0,4.00,,", Files.readAllLines(root.resolve("desempenho.csv")).get(1));
    }
}
