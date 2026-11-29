package br.pucminas.gadist;

import br.pucminas.gadist.clock.EventLog;
import br.pucminas.gadist.clock.LamportClock;
import br.pucminas.gadist.config.ClusterConfig;
import br.pucminas.gadist.coord.Coordinator;
import br.pucminas.gadist.coord.StateReplica;
import br.pucminas.gadist.election.BullyElection;
import br.pucminas.gadist.election.LeaderMonitor;
import br.pucminas.gadist.ga.CheckpointStore;
import br.pucminas.gadist.ga.GaConfig;
import br.pucminas.gadist.ga.Island;
import br.pucminas.gadist.net.FaultInjection;
import br.pucminas.gadist.net.NodeServiceImpl;
import br.pucminas.gadist.net.PeerClients;
import br.pucminas.gadist.rpc.Ack;
import br.pucminas.gadist.rpc.CoordinatorMsg;
import br.pucminas.gadist.rpc.CoordinatorState;
import br.pucminas.gadist.rpc.ElectionMsg;
import br.pucminas.gadist.rpc.ElectionReply;
import br.pucminas.gadist.rpc.FinalResult;
import br.pucminas.gadist.rpc.GaParams;
import br.pucminas.gadist.rpc.Header;
import br.pucminas.gadist.rpc.HeartbeatMsg;
import br.pucminas.gadist.rpc.Individual;
import br.pucminas.gadist.rpc.MigrateMsg;
import br.pucminas.gadist.rpc.ProgressMsg;
import br.pucminas.gadist.rpc.StartJobMsg;
import br.pucminas.gadist.rpc.StopJobMsg;
import br.pucminas.gadist.tsp.Tour;
import br.pucminas.gadist.tsp.TspInstance;
import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Um nó do cluster: ilha, participante da eleição e, se for o líder, coordenador. */
public final class Node implements Island.Listener {

    private static final Logger log = LoggerFactory.getLogger(Node.class);

    private final int id;
    private final ClusterConfig config;
    private final Path instancesDir;
    private final Path checkpointDir;
    private final FaultInjection faults = new FaultInjection();
    private final StateReplica replica = new StateReplica();
    private final Consumer<Coordinator.JobResult> onFinished;
    private final LamportClock clock;
    private final EventLog events;
    private final PeerClients peers;
    private final ScheduledExecutorService scheduler;
    private final BullyElection election;
    private final LeaderMonitor monitor;
    private final Coordinator coordinator;
    private final Server server;

    private final Object jobLock = new Object();
    private Island island;
    private String islandJobId = "";
    private final Set<String> finishedJobs = new HashSet<>();

    /** @param onFinished chamado neste nó quando o job termina; no líder, recebe o resultado */
    public Node(int id, ClusterConfig config, Path instancesDir, Path logDir, Path checkpointDir, long clockSkewMs,
            Consumer<Coordinator.JobResult> onFinished) throws IOException {
        this.id = id;
        this.config = config;
        this.instancesDir = instancesDir;
        this.checkpointDir = checkpointDir;
        this.onFinished = onFinished;
        this.clock = new LamportClock(EventLog.lastLamport(logDir, id));
        this.events = new EventLog(logDir, id, clockSkewMs);
        this.peers = new PeerClients(config, id, clock, events, faults, this::onHeader);
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "agenda");
            t.setDaemon(true);
            return t;
        });
        this.election = new BullyElection(id, peers.ring(), clock, events, peers, scheduler, this::header,
                new BullyElection.Listener() {
                    @Override
                    public void onLeaderChanged(int leader, long epoch) {
                        Node.this.onLeaderChanged(leader);
                    }

                    @Override
                    public void onCoordinatorAck(Ack ack) {
                        coordinator.onPeerJob(ack.getJobId());
                        if (ack.hasState()) {
                            coordinator.onPeerState(ack.getState());
                        }
                    }
                });
        this.monitor = new LeaderMonitor(election, this::sendHeartbeats);
        this.coordinator = new Coordinator(this, config, peers, clock, events, scheduler);
        this.server = Grpc.newServerBuilderForPort(config.node(id).port(), InsecureServerCredentials.create())
                .addService(new NodeServiceImpl(this)).build();
    }

    public void start() throws IOException {
        server.start();
        log.info("no {} ouvindo na porta {}", id, server.getPort());
        events.event(clock.tick(), "NODE_START", "porta " + server.getPort());
        monitor.start(scheduler);
        coordinator.start();
        election.startElection("inicializacao");
    }

    public void shutdown() {
        Island current;
        synchronized (jobLock) {
            current = island;
            island = null;
        }
        if (current != null) {
            current.stop();
        }
        scheduler.shutdownNow();
        server.shutdownNow();
        peers.shutdown();
        try {
            events.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---------- Lamport e cabeçalhos ----------

    /** Cada chamada é um evento de envio. */
    public Header header() {
        return Header.newBuilder().setSenderId(id).setLamport(clock.tick()).setEpoch(election.epoch()).build();
    }

    /** Toda mensagem recebida, pedido ou resposta, passa por aqui. */
    private long onHeader(Header h) {
        long now = clock.receive(h.getLamport());
        election.observeEpoch(h.getEpoch());
        peers.markAlive(h.getSenderId());
        return now;
    }

    private boolean fromOldEpoch(Header h) {
        return h.getEpoch() < election.epoch();
    }

    private Ack ack(boolean ok) {
        return Ack.newBuilder().setHeader(header()).setOk(ok).build();
    }

    // ---------- Eleição e monitoramento ----------

    private void onLeaderChanged(int leader) {
        coordinator.onLeaderChanged(leader == id);
        monitor.onHeartbeat();
    }

    private void sendHeartbeats() {
        String job = coordinator.jobId();
        CoordinatorState state = coordinator.snapshot();
        for (int peer : peers.ring()) {
            HeartbeatMsg msg = HeartbeatMsg.newBuilder()
                    .setHeader(header()).setLeaderId(id).setJobId(job).setState(state).build();
            peers.call(peer, stub -> stub.heartbeat(msg), Ack::getHeader,
                    election::checkRejection, failure -> peers.markSuspect(peer));
        }
    }

    public ElectionReply handleElection(ElectionMsg msg) {
        onHeader(msg.getHeader());
        return election.onElection(msg, header());
    }

    public Ack handleCoordinator(CoordinatorMsg msg) {
        onHeader(msg.getHeader());
        // Capturado antes de aceitar: se este nó era o líder, aceitar o novo líder apaga o estado dele.
        CoordinatorState known = knownCoordinatorState();
        boolean accepted = election.acceptLeader(msg.getLeaderId(), msg.getNewEpoch());
        Ack.Builder ack = Ack.newBuilder().setHeader(header()).setOk(accepted).setJobId(jobId());
        if (known != null) {
            ack.setState(known);
        }
        return ack.build();
    }

    public Ack handleHeartbeat(HeartbeatMsg msg) {
        onHeader(msg.getHeader());
        boolean accepted = election.acceptLeader(msg.getLeaderId(), msg.getHeader().getEpoch());
        if (accepted) {
            monitor.onHeartbeat();
            if (msg.hasState()) {
                replica.update(msg.getState(), msg.getHeader().getEpoch());
                finishIfLeaderFinished(msg.getState().getFinishedJobId());
            }
            String job = msg.getJobId();
            if (!job.isEmpty() && !job.equals(jobId()) && !isFinished(job)) {
                requestJob(msg.getLeaderId(), job);
            }
        }
        return ack(accepted);
    }

    /** O estado do coordenador que este nó conhece: o próprio, se for o líder, ou a última réplica. */
    private CoordinatorState knownCoordinatorState() {
        if (election.isLeader()) {
            CoordinatorState own = coordinator.snapshot();
            return own.getJobId().isEmpty() ? null : own;
        }
        StateReplica.Copy copy = replica.latest();
        if (copy == null || copy.state().getJobId().isEmpty()) {
            return null;
        }
        long aged = copy.state().getJobElapsedMs() + System.currentTimeMillis() - copy.receivedAtMs();
        return copy.state().toBuilder().setJobElapsedMs(aged).build();
    }

    /** O líder diz que o job acabou, mas o StopJob não chegou aqui: para a ilha por conta própria. */
    private void finishIfLeaderFinished(String finished) {
        if (finished.isEmpty() || isFinished(finished)) {
            return;
        }
        boolean wasRunning = finished.equals(jobId());
        finishJob(finished);
        if (wasRunning) {
            log.info("{} encerrado pelo lider (StopJob perdido), parando a ilha", finished);
            events.event(clock.tick(), "JOB_STOP_RECOVERED", finished);
            onFinished.accept(null);
        }
    }

    private void requestJob(int leader, String job) {
        log.info("fora do {}, pedindo o job ao lider", job);
        StartJobMsg msg = StartJobMsg.newBuilder().setHeader(header()).setJobId(job).build();
        peers.call(leader, stub -> stub.startJob(msg), Ack::getHeader, a -> { }, t -> { });
    }

    // ---------- Job ----------

    public Ack handleStartJob(StartJobMsg msg) {
        onHeader(msg.getHeader());
        if (msg.getInstance().isEmpty()) {
            coordinator.resendJob(msg.getHeader().getSenderId());
            return ack(true);
        }
        if (fromOldEpoch(msg.getHeader())) {
            return ack(false);
        }
        joinJob(msg.getJobId(), msg.getInstance(), fromProto(msg.getParams()));
        return ack(true);
    }

    private GaConfig fromProto(GaParams p) {
        return new GaConfig(p.getPopulation(), p.getTournamentK(), p.getCrossoverRate(), p.getMutationRate(),
                p.getElitism(), p.getMigrationInterval(), p.getMigrationSize(), p.getSeedBase(),
                config.ga().generationDelayMs());
    }

    /** Liga a ilha neste job. Não faz nada se ela já estiver nele ou se ele já tiver terminado. */
    public void joinJob(String job, String instance, GaConfig params) {
        synchronized (jobLock) {
            if (job.equals(islandJobId) || finishedJobs.contains(job)) {
                return;
            }
            if (island != null) {
                island.stop();
            }
            TspInstance tsp;
            try {
                tsp = TspInstance.load(instancesDir, instance);
            } catch (IOException e) {
                log.error("nao consegui carregar a instancia {}", instance, e);
                island = null;
                islandJobId = "";
                return;
            }
            Island.Snapshot checkpoint = CheckpointStore.load(checkpointDir, id, job, tsp.size()).orElse(null);
            island = new Island(tsp, params, id, this, config.checkpointInterval(), checkpoint);
            islandJobId = job;
            island.start();
            if (checkpoint == null) {
                log.info("ilha entrou no {}", job);
                events.event(clock.tick(), "ISLAND_START", job);
            } else {
                log.info("ilha retomou o {} do checkpoint da geracao {}", job, checkpoint.generation());
                events.event(clock.tick(), "ISLAND_RESUMED", job + " gen " + checkpoint.generation());
            }
        }
    }

    public FinalResult handleStopJob(StopJobMsg msg) {
        onHeader(msg.getHeader());
        if (fromOldEpoch(msg.getHeader())) {
            return FinalResult.newBuilder().setHeader(header()).build();
        }
        FinalResult result = finishJob(msg.getJobId());
        onFinished.accept(null);
        return result;
    }

    /** Para a ilha e devolve a melhor rota dela. */
    public FinalResult finishJob(String job) {
        Island stopped = null;
        synchronized (jobLock) {
            finishedJobs.add(job);
            if (job.equals(islandJobId)) {
                stopped = island;
                island = null;
                islandJobId = "";
            }
        }
        FinalResult.Builder result = FinalResult.newBuilder().setJobId(job);
        if (stopped != null) {
            stopped.stop();
            result.setBest(toProto(stopped.best())).setGenerations(stopped.generation());
            events.event(clock.tick(), "ISLAND_STOP", job + " custo " + stopped.best().cost()
                    + " gen " + stopped.generation());
        }
        return result.setHeader(header()).build();
    }

    public void onJobCompleted(Coordinator.JobResult result) {
        Tour best = result.best();
        log.info("===== RESULTADO {} =====", result.jobId());
        log.info("instancia: {}  motivo da parada: {}", result.instance(), result.stopReason());
        log.info("geracoes: {}  tempo: {} ms", result.generations(), result.elapsedMs());
        if (best != null) {
            log.info("melhor custo: {} (ilha {})  gap: {}%", best.cost(), result.bestNode(),
                    String.format("%.2f", gap(result) * 100));
            log.info("rota: {}", Arrays.toString(best.order()));
        }
        onFinished.accept(result);
    }

    private double gap(Coordinator.JobResult result) {
        try {
            return TspInstance.load(instancesDir, result.instance()).gap(result.best().cost());
        } catch (IOException e) {
            return Double.NaN;
        }
    }

    public String jobId() {
        synchronized (jobLock) {
            return islandJobId;
        }
    }

    public long jobElapsedMs() {
        synchronized (jobLock) {
            return island == null ? 0 : island.elapsedMs();
        }
    }

    public boolean hasFinishedJob() {
        synchronized (jobLock) {
            return !finishedJobs.isEmpty();
        }
    }

    public boolean isFinished(String job) {
        synchronized (jobLock) {
            return finishedJobs.contains(job);
        }
    }

    public Ack handleReportProgress(ProgressMsg msg) {
        onHeader(msg.getHeader());
        return ack(coordinator.onReport(msg));
    }

    // ---------- Eventos da ilha (rodam na thread da ilha) ----------

    @Override
    public void onNewBest(int generation, Tour best) {
        events.event(clock.tick(), "NEW_BEST", "custo " + best.cost() + " gen " + generation);
    }

    @Override
    public void onCheckpoint(Island.Snapshot snapshot) {
        String job = jobId();
        if (job.isEmpty()) {
            return;
        }
        try {
            CheckpointStore.save(checkpointDir, id, job, snapshot);
            events.event(clock.tick(), "CHECKPOINT", "gen " + snapshot.generation());
        } catch (IOException e) {
            log.warn("nao consegui gravar o checkpoint: {}", e.toString());
        }
    }

    @Override
    public void onMigration(int generation, List<Tour> best) {
        events.event(clock.tick(), "MIGRATION_ROUND", "gen " + generation);
        List<Individual> migrants = best.stream().map(this::toProto).toList();
        sendMigrants(generation, migrants, 0);
    }

    /** Envia ao primeiro nó vivo do anel. Quem está suspeito só recebe uma sonda vazia. */
    private void sendMigrants(int generation, List<Individual> migrants, int from) {
        List<Integer> ring = peers.ring();
        String job = jobId();
        if (job.isEmpty()) {
            return;
        }
        for (int i = from; i < ring.size(); i++) {
            int peer = ring.get(i);
            Header h = header();
            MigrateMsg.Builder msg = MigrateMsg.newBuilder().setHeader(h).setJobId(job).setGeneration(generation);
            if (peers.isSuspect(peer)) {
                MigrateMsg probe = msg.build();
                peers.call(peer, stub -> stub.migrate(probe), Ack::getHeader, a -> { }, t -> { });
                continue;
            }
            MigrateMsg real = msg.addAllMigrants(migrants).build();
            events.message(h.getLamport(), "MIGRATION_SEND", "gen " + generation, peer, h.getLamport());
            int next = i + 1;
            peers.call(peer, stub -> stub.migrate(real), Ack::getHeader, a -> { }, failure -> {
                peers.markSuspect(peer);
                sendMigrants(generation, migrants, next);
            });
            return;
        }
    }

    public Ack handleMigrate(MigrateMsg msg) {
        long now = onHeader(msg.getHeader());
        if (msg.getMigrantsCount() == 0) {
            return ack(true);
        }
        synchronized (jobLock) {
            if (island == null || !msg.getJobId().equals(islandJobId)) {
                return ack(false);
            }
            int accepted = island.receiveMigrants(msg.getMigrantsList().stream().map(Node::toTour).toList());
            if (accepted < msg.getMigrantsCount()) {
                events.event(clock.tick(), "MIGRANT_REJECTED",
                        (msg.getMigrantsCount() - accepted) + " invalidos do no " + msg.getHeader().getSenderId());
            }
            if (accepted == 0) {
                return ack(false);
            }
        }
        events.message(now, "MIGRATION_RECV", "gen " + msg.getGeneration(),
                msg.getHeader().getSenderId(), msg.getHeader().getLamport());
        return ack(true);
    }

    @Override
    public void onProgress(int generation, Tour best, double avgCost) {
        long elapsed;
        String job;
        synchronized (jobLock) {
            job = islandJobId;
            elapsed = island == null ? 0 : island.elapsedMs();
        }
        if (job.isEmpty()) {
            return; // a ilha foi parada enquanto terminava a geração
        }
        ProgressMsg msg = ProgressMsg.newBuilder()
                .setHeader(header()).setJobId(job).setGeneration(generation)
                .setBest(toProto(best)).setAvgCost(avgCost).setJobElapsedMs(elapsed).build();
        int leader = election.leaderId();
        if (leader == id) {
            coordinator.onReport(msg);
        } else if (leader != BullyElection.NO_LEADER) {
            peers.call(leader, stub -> stub.reportProgress(msg), Ack::getHeader, a -> { },
                    failure -> election.startElection("ReportProgress falhou"));
        }
    }

    // ---------- Conversões ----------

    public Individual toProto(Tour t) {
        Individual.Builder b = Individual.newBuilder().setCost(t.cost()).setOriginIsland(id);
        for (int city : t.order()) {
            b.addTour(city);
        }
        return b.build();
    }

    public static Tour toTour(Individual i) {
        int[] order = new int[i.getTourCount()];
        for (int k = 0; k < order.length; k++) {
            order[k] = i.getTour(k);
        }
        return new Tour(order, i.getCost());
    }

    // ---------- Consultas para testes ----------

    public int id() {
        return id;
    }

    public BullyElection election() {
        return election;
    }

    public Coordinator coordinator() {
        return coordinator;
    }

    public PeerClients peers() {
        return peers;
    }

    public List<Integer> ring() {
        return new ArrayList<>(peers.ring());
    }

    public FaultInjection faults() {
        return faults;
    }

    public StateReplica replica() {
        return replica;
    }

    public int islandGeneration() {
        synchronized (jobLock) {
            return island == null ? 0 : island.generation();
        }
    }

    public int port() {
        return server.getPort();
    }
}
