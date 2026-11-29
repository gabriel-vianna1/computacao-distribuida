package br.pucminas.gadist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.pucminas.gadist.config.ClusterConfig;
import br.pucminas.gadist.coord.Coordinator;
import br.pucminas.gadist.rpc.ProgressMsg;
import br.pucminas.gadist.tools.LogMerger;
import br.pucminas.gadist.tsp.Tour;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Cenários da seção 11 do plano, com nós de verdade conversando por gRPC em localhost. */
@Timeout(120)
class ClusterTest {

    @TempDir
    Path logs;

    @TempDir
    Path checkpoints;

    private final Map<Integer, Node> nodes = new HashMap<>();
    private ClusterConfig config;

    @AfterEach
    void tearDown() {
        new ArrayList<>(nodes.values()).forEach(Node::shutdown);
    }

    private void configure(int count, String... extra) throws IOException {
        List<String> spec = new ArrayList<>();
        for (int id = 1; id <= count; id++) {
            try (ServerSocket s = new ServerSocket(0)) {
                spec.add(id + "@127.0.0.1:" + s.getLocalPort());
            }
        }
        Properties p = new Properties();
        p.setProperty("nodes", String.join(",", spec));
        p.setProperty("instance", "berlin52");
        for (int i = 0; i < extra.length; i += 2) {
            p.setProperty(extra[i], extra[i + 1]);
        }
        config = new ClusterConfig(p);
    }

    private Node boot(int id) throws IOException {
        Node n = new Node(id, config, Path.of("instances"), logs, checkpoints, 0, r -> { });
        n.start();
        nodes.put(id, n);
        return n;
    }

    private void kill(int id) {
        nodes.remove(id).shutdown();
    }

    private static void await(String what, long timeoutMs, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean()) {
            assertTrue(System.currentTimeMillis() < deadline, "tempo esgotado esperando: " + what);
            Thread.sleep(25);
        }
    }

    private void awaitLeader(int leader, long epoch) throws InterruptedException {
        try {
            await("líder " + leader + " na época " + epoch, 15000, () -> nodes.values().stream().allMatch(
                    n -> n.election().leaderId() == leader && n.election().epoch() == epoch));
        } catch (AssertionError e) {
            StringBuilder state = new StringBuilder();
            nodes.forEach((id, n) -> state.append(" no ").append(id).append(": lider ")
                    .append(n.election().leaderId()).append(" epoca ").append(n.election().epoch()).append(';'));
            throw new AssertionError(e.getMessage() + " | estado:" + state, e);
        }
    }

    /** Cenário 1. */
    @Test
    void threeNodesElectHighestIdRunJobAndStop() throws Exception {
        configure(3, "stop.maxGenerations", "400", "stop.noImprovementRounds", "1000");
        boot(1);
        boot(2);
        boot(3);
        awaitLeader(3, 1);
        await("resultado", 30000, () -> nodes.get(3).coordinator().result() != null);

        Coordinator.JobResult r = nodes.get(3).coordinator().result();
        assertEquals("berlin52", r.instance());
        assertTrue(r.generations() >= 400);
        assertTrue(Tour.isPermutation(r.best().order(), 52));
        await("ilhas paradas", 5000, () -> nodes.values().stream().allMatch(n -> n.jobId().isEmpty()));
    }

    /** Cenários 2 e 3: derruba o líder e depois religa. O job é o mesmo do começo ao fim. */
    @Test
    void leaderCrashKeepsJobAndRestartedLeaderTakesOverWithHigherEpoch() throws Exception {
        configure(3, "ga.generationDelayMs", "5", "stop.noImprovementRounds", "100000", "stop.maxGenerations", "100000");
        boot(1);
        boot(2);
        boot(3);
        awaitLeader(3, 1);
        await("job", 10000, () -> !nodes.get(1).jobId().isEmpty());
        String job = nodes.get(1).jobId();

        long crash = System.currentTimeMillis();
        kill(3);
        awaitLeader(2, 2);
        long failover = System.currentTimeMillis() - crash;
        assertTrue(failover < 7000, "failover demorou " + failover + " ms");
        assertEquals(job, nodes.get(1).jobId());
        assertEquals(job, nodes.get(2).jobId());
        await("novo líder coordena o job", 5000, () -> job.equals(nodes.get(2).coordinator().jobId()));

        boot(3);
        awaitLeader(3, 3);
        await("nó 3 volta ao job e coordena", 10000, () -> job.equals(nodes.get(3).jobId())
                && job.equals(nodes.get(3).coordinator().jobId()));
        assertEquals(job, nodes.get(1).jobId());
        assertEquals("", nodes.get(2).coordinator().jobId(), "líder antigo deixa de coordenar");
    }

    /** Com rodadas mais longas que a estabilização de 2 s, nenhum relatório chega a tempo de revelar o job. */
    @Test
    void restartedLeaderDoesNotStartNewJobWhenReportsAreSlow() throws Exception {
        configure(3, "ga.generationDelayMs", "400", "stop.noImprovementRounds", "100000",
                "stop.maxGenerations", "100000");
        boot(1);
        boot(2);
        boot(3);
        awaitLeader(3, 1);
        await("job", 10000, () -> !nodes.get(1).jobId().isEmpty());
        String job = nodes.get(1).jobId();

        kill(3);
        awaitLeader(2, 2);
        boot(3);
        awaitLeader(3, 3);
        Thread.sleep(3000);
        assertEquals(job, nodes.get(1).jobId());
        assertEquals(job, nodes.get(3).coordinator().jobId());
        await("nó 3 volta ao job", 5000, () -> job.equals(nodes.get(3).jobId()));
    }

    /** Cenário 4 e seção 8: o anel pula o nó morto e o nó religado pede o job de volta. */
    @Test
    void ringSkipsDeadIslandAndRestartedIslandRejoinsJob() throws Exception {
        configure(3, "ga.generationDelayMs", "2", "stop.noImprovementRounds", "100000", "stop.maxGenerations", "100000");
        boot(1);
        boot(2);
        boot(3);
        awaitLeader(3, 1);
        await("job", 10000, () -> !nodes.get(1).jobId().isEmpty());
        String job = nodes.get(1).jobId();

        kill(1);
        await("nó 1 suspeito", 5000, () -> nodes.get(3).peers().isSuspect(1));
        Thread.sleep(1500);
        long recvBefore = count("MIGRATION_RECV", 2);
        Thread.sleep(1500);
        assertTrue(count("MIGRATION_RECV", 2) > recvBefore, "nó 3 deveria enviar ao nó 2, pulando o 1");
        assertEquals(3, nodes.get(3).election().leaderId());

        boot(1);
        await("nó 1 de volta ao job", 10000, () -> job.equals(nodes.get(1).jobId()));
        await("nó 1 fora dos suspeitos", 10000, () -> !nodes.get(3).peers().isSuspect(1));
        assertEquals(1, nodes.get(1).election().epoch());
    }

    /** Cenário 5, com a verificação feita pela própria ferramenta. */
    @Test
    void mergedLogPreservesCausalityOfMigrations() throws Exception {
        configure(3, "stop.maxGenerations", "500", "stop.noImprovementRounds", "1000");
        boot(1);
        boot(2);
        boot(3);
        await("resultado", 30000, () -> nodes.containsKey(3) && nodes.get(3).coordinator().result() != null);
        Thread.sleep(300);
        LogMerger.Report r = LogMerger.merge(logs);
        assertTrue(r.migrationsChecked() > 0);
        assertEquals(0, r.causalViolations());
        assertEquals(0, r.missingSends());
    }

    @Test
    void singleNodeClusterRunsAlone() throws Exception {
        configure(1, "stop.maxGenerations", "200", "stop.noImprovementRounds", "1000");
        boot(1);
        await("resultado", 20000, () -> nodes.get(1).coordinator().result() != null);
        assertNotNull(nodes.get(1).coordinator().result().best());
        assertFalse(nodes.get(1).coordinator().result().stopReason().isEmpty());
    }

    /** Uma ilha parando pode soltar um último relatório sem job; o líder não pode tratá-lo como job. */
    @Test
    void reportWithoutJobIsRefused() throws Exception {
        configure(1, "stop.maxGenerations", "100", "stop.noImprovementRounds", "1000");
        boot(1);
        await("resultado", 20000, () -> nodes.get(1).coordinator().result() != null);
        ProgressMsg empty = ProgressMsg.newBuilder().setHeader(nodes.get(1).header()).build();
        assertFalse(nodes.get(1).handleReportProgress(empty).getOk());
    }

    // ---------- Entrega 2: réplicas e tratamento de falhas ----------

    /**
     * O novo líder já começa com o melhor global replicado, sem esperar relatórios. Com rodadas de cerca
     * de 8 s, nenhum relatório chega nas janelas medidas: o estado só pode ter vindo das réplicas.
     */
    @Test
    void newLeaderRestoresReplicatedCoordinatorState() throws Exception {
        configure(3, "ga.generationDelayMs", "40", "ga.migrationInterval", "200",
                "stop.noImprovementRounds", "100000", "stop.maxGenerations", "100000");
        boot(1);
        boot(2);
        boot(3);
        awaitLeader(3, 1);
        await("melhor global no líder", 15000, () -> nodes.get(3).coordinator().bestCost() > 0);
        Thread.sleep(1500); // pelo menos um heartbeat levando o estado
        long bestAtCrash = nodes.get(3).coordinator().bestCost();
        String job = nodes.get(3).coordinator().jobId();

        kill(3);
        awaitLeader(2, 2);
        await("estado restaurado", 500, () -> nodes.get(2).coordinator().bestCost() > 0);
        assertTrue(nodes.get(2).coordinator().bestCost() <= bestAtCrash);
        assertEquals(job, nodes.get(2).coordinator().jobId());

        // O nó 3 volta sem memória nenhuma e retoma a liderança: recebe o estado nas respostas ao Coordinator.
        boot(3);
        awaitLeader(3, 3);
        await("líder religado recebe o estado replicado", 1000, () -> nodes.get(3).coordinator().bestCost() > 0);
        assertTrue(nodes.get(3).coordinator().bestCost() <= bestAtCrash);
    }

    /** Ilha que cai e volta retoma a população do checkpoint em vez de recomeçar do zero. */
    @Test
    void restartedIslandResumesFromCheckpoint() throws Exception {
        configure(3, "ga.generationDelayMs", "2", "ga.checkpointInterval", "50",
                "stop.noImprovementRounds", "100000", "stop.maxGenerations", "100000");
        boot(1);
        boot(2);
        boot(3);
        awaitLeader(3, 1);
        await("ilha 1 avançada", 20000, () -> nodes.get(1).islandGeneration() >= 200);
        String job = nodes.get(1).jobId();

        kill(1);
        boot(1);
        await("nó 1 de volta ao job", 10000, () -> job.equals(nodes.get(1).jobId()));
        assertTrue(nodes.get(1).islandGeneration() >= 150, "recomeçou do zero: " + nodes.get(1).islandGeneration());
    }

    /** Um StopJob perdido não deixa a ilha rodando para sempre: o heartbeat avisa que o job acabou. */
    @Test
    void lostStopJobIsRecoveredThroughHeartbeat() throws Exception {
        configure(3, "ga.generationDelayMs", "2", "stop.maxGenerations", "300", "stop.noImprovementRounds", "100000");
        boot(1);
        boot(2);
        boot(3);
        nodes.get(1).faults().dropIncoming("StopJob");
        await("resultado", 30000, () -> nodes.get(3).coordinator().result() != null);
        await("ilha 1 parada pelo heartbeat", 5000, () -> nodes.get(1).jobId().isEmpty());
    }

    /** Partição: o lado majoritário elege outro líder; ao curar, sobra um líder só e um job só. */
    @Test
    void partitionHealsIntoSingleLeaderAndSingleJob() throws Exception {
        configure(3, "ga.generationDelayMs", "5", "stop.noImprovementRounds", "100000",
                "stop.maxGenerations", "100000");
        boot(1);
        boot(2);
        boot(3);
        awaitLeader(3, 1);
        await("job", 10000, () -> !nodes.get(1).jobId().isEmpty());
        String job = nodes.get(1).jobId();

        nodes.get(3).faults().partition(1, 2);
        nodes.get(1).faults().partition(3);
        nodes.get(2).faults().partition(3);
        await("lado majoritário elege o nó 2", 15000, () -> nodes.get(1).election().leaderId() == 2
                && nodes.get(2).election().isLeader());
        assertEquals(job, nodes.get(2).coordinator().jobId());

        nodes.values().forEach(n -> n.faults().heal());
        await("um único líder após a cura", 20000, () -> nodes.values().stream().allMatch(
                n -> n.election().leaderId() == 3 && n.election().epoch() >= 3));
        assertEquals("", nodes.get(2).coordinator().jobId(), "o líder da partição deixa de coordenar");
        await("todos no mesmo job", 10000, () -> nodes.values().stream().allMatch(n -> job.equals(n.jobId())));
    }

    private long count(String type, int node) throws IOException {
        return LogMerger.merge(logs).timeline().stream()
                .filter(e -> e.type().equals(type) && e.node() == node).count();
    }
}
