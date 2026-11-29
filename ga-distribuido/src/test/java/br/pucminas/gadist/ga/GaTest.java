package br.pucminas.gadist.ga;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.pucminas.gadist.tsp.Tour;
import br.pucminas.gadist.tsp.TspInstance;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GaTest {

    @Test
    void islandEmitsCheckpointsAndResumesFromThem(@TempDir Path dir) throws IOException {
        TspInstance tsp = TspInstance.load(Path.of("instances"), "berlin52");
        List<Island.Snapshot> snapshots = new ArrayList<>();
        Island island = new Island(tsp, smallParams(), 1, new Island.Listener() {
            @Override
            public void onCheckpoint(Island.Snapshot s) {
                snapshots.add(s);
            }
        }, 100, null);
        for (int g = 0; g < 250; g++) {
            island.step();
        }
        assertEquals(List.of(100, 200), snapshots.stream().map(Island.Snapshot::generation).toList());

        Island.Snapshot last = snapshots.get(1);
        CheckpointStore.save(dir, 1, "job-x", last);
        assertTrue(CheckpointStore.load(dir, 1, "outro-job", 52).isEmpty());
        Island.Snapshot loaded = CheckpointStore.load(dir, 1, "job-x", 52).orElseThrow();
        assertEquals(200, loaded.generation());
        assertEquals(last.population().get(0).cost(), loaded.population().get(0).cost());

        Island resumed = new Island(tsp, smallParams(), 1, Island.Listener.NOOP, 100, loaded);
        assertEquals(200, resumed.generation());
        assertEquals(last.population().get(0).cost(), resumed.best().cost());
        resumed.step();
        assertEquals(201, resumed.generation());
    }

    @Test
    void checkpointOfAnotherInstanceSizeIsIgnored(@TempDir Path dir) throws IOException {
        TspInstance tsp = TspInstance.load(Path.of("instances"), "berlin52");
        Island island = new Island(tsp, smallParams(), 1, Island.Listener.NOOP);
        CheckpointStore.save(dir, 1, "job-x", new Island.Snapshot(50, island.population()));
        assertTrue(CheckpointStore.load(dir, 1, "job-x", 100).isEmpty());
    }

    @Test
    void invalidOrForgedMigrantsAreRejected() throws IOException {
        TspInstance tsp = TspInstance.load(Path.of("instances"), "berlin52");
        Island island = new Island(tsp, smallParams(), 1, Island.Listener.NOOP);
        int[] valid = Operators.randomPermutation(52, new Random(3));
        Tour forgedCost = new Tour(valid, 1);
        Tour broken = new Tour(new int[] {0, 0, 1}, 1);
        assertEquals(1, island.receiveMigrants(List.of(forgedCost, broken)));
        island.step();
        assertTrue(island.best().cost() > 1, "o custo do remetente não pode ser aceito sem recalcular");
    }

    @Test
    void orderCrossoverKeepsSegmentOfFirstParentAndOrderOfSecond() {
        int[] a = {0, 1, 2, 3, 4, 5, 6, 7};
        int[] b = {7, 6, 5, 4, 3, 2, 1, 0};
        int[] child = Operators.orderCrossover(a, b, 2, 4);
        // trecho [2..4] vem de a; o resto segue b a partir da posição 5: 1, 0, 7, 6, 5 (dando a volta)
        assertArrayEquals(new int[] {6, 5, 2, 3, 4, 1, 0, 7}, child);
    }

    @Test
    void randomOperatorsAlwaysProducePermutations() {
        Random rnd = new Random(1);
        int n = 30;
        for (int i = 0; i < 2000; i++) {
            int[] a = Operators.randomPermutation(n, rnd);
            int[] b = Operators.randomPermutation(n, rnd);
            int[] child = Operators.orderCrossover(a, b, rnd);
            assertTrue(Tour.isPermutation(child, n));
            Operators.invertSegment(child, rnd);
            assertTrue(Tour.isPermutation(child, n));
        }
    }

    @Test
    void inversionReversesExactlyTheSegment() {
        int[] t = {0, 1, 2, 3, 4, 5};
        Operators.invert(t, 1, 4);
        assertArrayEquals(new int[] {0, 4, 3, 2, 1, 5}, t);
    }

    @Test
    void tournamentPicksBestAmongAllWhenKIsLarge() {
        List<Tour> pop = new ArrayList<>();
        for (int c = 1; c <= 5; c++) {
            pop.add(new Tour(new int[] {0}, c * 10L));
        }
        Random rnd = new Random(2);
        int bestWins = 0;
        for (int i = 0; i < 200; i++) {
            if (Operators.tournament(pop, 20, rnd) == pop.get(0)) {
                bestWins++;
            }
        }
        assertTrue(bestWins > 190, "torneio grande deve quase sempre escolher o melhor: " + bestWins);
        assertSame(pop.get(0), Operators.tournament(pop.subList(0, 1), 5, rnd));
    }

    @Test
    void migrationBufferDrainsInArrivalOrder() {
        MigrationBuffer buf = new MigrationBuffer();
        Tour a = new Tour(new int[] {0, 1}, 1);
        Tour b = new Tour(new int[] {1, 0}, 2);
        buf.offer(List.of(a, b));
        assertEquals(List.of(a, b), buf.drain());
        assertTrue(buf.drain().isEmpty());
    }

    @Test
    void migrantsReplaceWorstAndNewGenerationKeepsElite() throws IOException {
        TspInstance tsp = TspInstance.load(Path.of("instances"), "berlin52");
        Island island = new Island(tsp, smallParams(), 1, Island.Listener.NOOP);
        Tour worstBefore = island.worst();
        Tour migrant = new Tour(Operators.randomPermutation(52, new Random(9)), 1); // custo artificial: vira o melhor
        island.incorporate(List.of(migrant));
        assertEquals(1, island.best().cost());
        assertFalse(island.population().contains(worstBefore));
        island.step();
        assertEquals(1, island.best().cost(), "elitismo preserva o melhor");
    }

    @Test
    void islandCallsListenerEveryMigrationInterval() throws Exception {
        TspInstance tsp = TspInstance.load(Path.of("instances"), "berlin52");
        AtomicInteger migrations = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(3);
        Island.Listener listener = new Island.Listener() {
            @Override
            public void onMigration(int generation, List<Tour> best) {
                assertEquals(0, generation % 50);
                assertEquals(5, best.size());
                migrations.incrementAndGet();
            }

            @Override
            public void onProgress(int generation, Tour best, double avgCost) {
                done.countDown();
            }
        };
        Island island = new Island(tsp, smallParams(), 1, listener);
        island.start();
        assertTrue(done.await(20, TimeUnit.SECONDS));
        island.stop();
        assertTrue(migrations.get() >= 3);
    }

    @Test
    void stoppingFromTheIslandThreadDoesNotWaitForItself() throws Exception {
        TspInstance tsp = TspInstance.load(Path.of("instances"), "berlin52");
        CountDownLatch stopped = new CountDownLatch(1);
        AtomicLong tookMs = new AtomicLong();
        Island[] island = new Island[1];
        island[0] = new Island(tsp, smallParams(), 1, new Island.Listener() {
            @Override
            public void onProgress(int generation, Tour best, double avgCost) {
                long t0 = System.currentTimeMillis();
                island[0].stop();
                tookMs.set(System.currentTimeMillis() - t0);
                stopped.countDown();
            }
        });
        island[0].start();
        assertTrue(stopped.await(10, TimeUnit.SECONDS));
        assertTrue(tookMs.get() < 200, "esperou por si mesma: " + tookMs.get() + " ms");
    }

    /** Etapa 1 do plano: em um único nó, o GA precisa chegar perto de 7542 no berlin52. */
    @Test
    void singleIslandGetsCloseToOptimumOnBerlin52() throws IOException {
        TspInstance tsp = TspInstance.load(Path.of("instances"), "berlin52");
        Island island = new Island(tsp, new GaConfig(200, 5, 0.9, 0.2, 2, 50, 5, 42L, 0), 1, Island.Listener.NOOP);
        for (int g = 0; g < 5000; g++) {
            island.step();
        }
        double gap = tsp.gap(island.best().cost());
        System.out.printf("berlin52 ilha unica: custo=%d gap=%.2f%%%n", island.best().cost(), gap * 100);
        assertTrue(Tour.isPermutation(island.best().order(), 52));
        assertEquals(tsp.cost(island.best().order()), island.best().cost());
        assertTrue(gap < 0.15, "gap alto: " + gap);
    }

    private static GaConfig smallParams() {
        return new GaConfig(50, 5, 0.9, 0.2, 2, 50, 5, 42L, 0);
    }
}
