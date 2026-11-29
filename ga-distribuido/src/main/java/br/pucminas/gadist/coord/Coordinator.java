package br.pucminas.gadist.coord;

import br.pucminas.gadist.Node;
import br.pucminas.gadist.clock.EventLog;
import br.pucminas.gadist.clock.LamportClock;
import br.pucminas.gadist.config.ClusterConfig;
import br.pucminas.gadist.net.PeerClients;
import br.pucminas.gadist.rpc.CoordinatorState;
import br.pucminas.gadist.rpc.FinalResult;
import br.pucminas.gadist.rpc.GaParams;
import br.pucminas.gadist.rpc.ProgressMsg;
import br.pucminas.gadist.rpc.StartJobMsg;
import br.pucminas.gadist.rpc.StopJobMsg;
import br.pucminas.gadist.tsp.Tour;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Papel ativo só no líder: inicia o job, recebe relatórios, mantém o melhor global e decide a parada. */
public final class Coordinator {

    public record JobResult(String jobId, String instance, Tour best, int bestNode, int generations,
            String stopReason, long elapsedMs) {
    }

    private static final Logger log = LoggerFactory.getLogger(Coordinator.class);
    private static final long STABILIZATION_MS = 2000;

    private final Node node;
    private final ClusterConfig config;
    private final PeerClients peers;
    private final LamportClock clock;
    private final EventLog events;
    private final ScheduledExecutorService scheduler;

    private boolean active;
    private String jobId = "";
    private boolean stopping;
    private GlobalBest best;
    private long jobStartMs;
    private int maxGeneration;
    private int lastRound;
    private boolean improvedThisRound;
    private int roundsWithoutImprovement;
    private volatile JobResult result;
    private String lastFinishedJob = "";
    private long stateVersion;

    public Coordinator(Node node, ClusterConfig config, PeerClients peers, LamportClock clock, EventLog events,
            ScheduledExecutorService scheduler) {
        this.node = node;
        this.config = config;
        this.peers = peers;
        this.clock = clock;
        this.events = events;
        this.scheduler = scheduler;
    }

    public void start() {
        scheduler.scheduleAtFixedRate(this::checkTimeLimit, 1, 1, TimeUnit.SECONDS);
    }

    public synchronized void onLeaderChanged(boolean selfIsLeader) {
        if (!selfIsLeader) {
            active = false;
            jobId = "";
            return;
        }
        active = true;
        StateReplica.Copy copy = node.replica().latest();
        String job = node.jobId();
        if (job.isEmpty() && copy != null && !copy.state().getJobId().isEmpty()
                && !node.isFinished(copy.state().getJobId())) {
            job = copy.state().getJobId();
            node.joinJob(job, config.instance(), config.ga());
        }
        if (!job.isEmpty()) {
            adopt(job, node.jobElapsedMs());
            if (copy != null && job.equals(copy.state().getJobId())) {
                restore(copy);
            }
        } else {
            scheduler.schedule(this::startJobIfIdle, STABILIZATION_MS, TimeUnit.MILLISECONDS);
        }
    }

    /** Um nó contou, ao responder ao Coordinator, em qual job está. */
    public synchronized void onPeerJob(String job) {
        if (active && jobId.isEmpty() && !job.isEmpty() && !node.isFinished(job)) {
            adopt(job, 0);
            node.joinJob(job, config.instance(), config.ga());
        }
    }

    private synchronized void startJobIfIdle() {
        if (!active || !jobId.isEmpty() || node.hasFinishedJob()) {
            return;
        }
        String newJob = "job-" + System.currentTimeMillis();
        resetJob(newJob, 0);
        log.info("iniciando {} com a instancia {}", newJob, config.instance());
        events.event(clock.tick(), "JOB_START", newJob + " instancia " + config.instance());
        node.joinJob(newJob, config.instance(), config.ga());
        for (int peer : peers.ring()) {
            sendStartJob(peer);
        }
    }

    /** Um nó mandou, ao aceitar este líder, a cópia do estado que conhecia. */
    public synchronized void onPeerState(CoordinatorState state) {
        if (active && !stopping && jobId.equals(state.getJobId())) {
            restore(new StateReplica.Copy(state, 0, System.currentTimeMillis()));
        }
    }

    /**
     * Continua de onde o líder anterior parou. Pode ser chamado com várias cópias (heartbeat e respostas
     * ao Coordinator): cada uma só melhora o que já se sabe, nunca volta atrás.
     */
    private void restore(StateReplica.Copy copy) {
        CoordinatorState s = copy.state();
        boolean changed = false;
        if (s.hasBest() && (best.best() == null || s.getBest().getCost() < best.best().cost())) {
            best.seed(s.getBestNode(), s.getBestLamport(), Node.toTour(s.getBest()));
            changed = true;
        }
        if (s.getMaxGeneration() > maxGeneration) {
            maxGeneration = s.getMaxGeneration();
            lastRound = maxGeneration / config.ga().migrationInterval();
            roundsWithoutImprovement = s.getRoundsWithoutImprovement();
            changed = true;
        }
        jobStartMs = Math.min(jobStartMs, copy.receivedAtMs() - s.getJobElapsedMs());
        if (!changed) {
            return; // cópia igual ou mais antiga do que o já sabido
        }
        log.info("estado do coordenador restaurado da replica: melhor {}, geracao {}",
                s.hasBest() ? s.getBest().getCost() : "-", s.getMaxGeneration());
        events.event(clock.tick(), "STATE_RESTORED", "versao " + s.getVersion() + " melhor "
                + (s.hasBest() ? s.getBest().getCost() : "-") + " gen " + s.getMaxGeneration());
    }

    /** Estado que vai em cada heartbeat para os backups. */
    public synchronized CoordinatorState snapshot() {
        CoordinatorState.Builder b = CoordinatorState.newBuilder()
                .setVersion(++stateVersion).setJobId(jobId).setInstance(config.instance())
                .setFinishedJobId(lastFinishedJob);
        if (!jobId.isEmpty()) {
            b.setJobElapsedMs(System.currentTimeMillis() - jobStartMs)
                    .setMaxGeneration(maxGeneration).setRoundsWithoutImprovement(roundsWithoutImprovement);
            Tour t = best.best();
            if (t != null) {
                b.setBest(node.toProto(t)).setBestNode(best.bestNode()).setBestLamport(best.bestLamport());
            }
        }
        return b.build();
    }

    private void adopt(String job, long elapsedMs) {
        resetJob(job, elapsedMs);
        log.info("assumindo a coordenacao do {}", job);
        events.event(clock.tick(), "JOB_ADOPTED", job);
    }

    private void resetJob(String job, long elapsedMs) {
        jobId = job;
        stopping = false;
        best = new GlobalBest();
        jobStartMs = System.currentTimeMillis() - elapsedMs;
        maxGeneration = 0;
        lastRound = 0;
        improvedThisRound = false;
        roundsWithoutImprovement = 0;
    }

    /** Reenvio sob demanda para um nó que percebeu pelo heartbeat que está fora do job. */
    public synchronized void resendJob(int peer) {
        if (active && !jobId.isEmpty() && !stopping) {
            events.event(clock.tick(), "JOB_RESENT", "para no " + peer);
            sendStartJob(peer);
        }
    }

    private void sendStartJob(int peer) {
        StartJobMsg msg = StartJobMsg.newBuilder()
                .setHeader(node.header()).setJobId(jobId).setInstance(config.instance())
                .setParams(toProto()).build();
        peers.call(peer, stub -> stub.startJob(msg), a -> a.getHeader(), a -> { },
                t -> log.warn("StartJob nao chegou ao no {}: {}", peer, t.toString()));
    }

    private GaParams toProto() {
        var ga = config.ga();
        return GaParams.newBuilder()
                .setPopulation(ga.population()).setTournamentK(ga.tournamentK())
                .setCrossoverRate(ga.crossoverRate()).setMutationRate(ga.mutationRate())
                .setElitism(ga.elitism()).setMigrationInterval(ga.migrationInterval())
                .setMigrationSize(ga.migrationSize()).setSeedBase(ga.seedBase()).build();
    }

    public synchronized boolean onReport(ProgressMsg msg) {
        if (!active || stopping || msg.getJobId().isEmpty()) {
            return false;
        }
        if (jobId.isEmpty()) {
            if (node.isFinished(msg.getJobId())) {
                return false;
            }
            // Líder que reiniciou: o job continua, e ele descobre qual é pelos relatórios.
            adopt(msg.getJobId(), msg.getJobElapsedMs());
            node.joinJob(jobId, config.instance(), config.ga());
        }
        if (!jobId.equals(msg.getJobId())) {
            return false;
        }
        int sender = msg.getHeader().getSenderId();
        Tour tour = Node.toTour(msg.getBest());
        GlobalBest.Outcome outcome = best.offer(sender, msg.getHeader().getLamport(), tour);
        if (outcome == GlobalBest.Outcome.STALE) {
            events.event(clock.tick(), "REPORT_STALE", "no " + sender + " gen " + msg.getGeneration());
            return false;
        }
        if (outcome == GlobalBest.Outcome.IMPROVED) {
            improvedThisRound = true;
            log.info("melhor global {} (no {}, geracao {})", tour.cost(), sender, msg.getGeneration());
            events.event(clock.tick(), "GLOBAL_BEST", "custo " + tour.cost() + " no " + sender);
        }
        jobStartMs = Math.min(jobStartMs, System.currentTimeMillis() - msg.getJobElapsedMs());
        maxGeneration = Math.max(maxGeneration, msg.getGeneration());
        closeRounds();

        if (maxGeneration >= config.maxGenerations()) {
            stop(config.maxGenerations() + " geracoes");
        } else if (roundsWithoutImprovement >= config.maxRoundsWithoutImprovement()) {
            stop(config.maxRoundsWithoutImprovement() + " rodadas sem melhora");
        }
        return true;
    }

    /** Uma rodada de relatório termina quando alguma ilha passa do próximo múltiplo do intervalo. */
    private void closeRounds() {
        int round = maxGeneration / config.ga().migrationInterval();
        if (round > lastRound) {
            roundsWithoutImprovement = improvedThisRound ? 0 : roundsWithoutImprovement + 1;
            improvedThisRound = false;
            lastRound = round;
        }
    }

    private synchronized void checkTimeLimit() {
        try {
            if (active && !jobId.isEmpty() && !stopping
                    && System.currentTimeMillis() - jobStartMs >= config.maxSeconds() * 1000L) {
                stop(config.maxSeconds() + " s de execucao");
            }
        } catch (RuntimeException e) {
            log.error("erro checando o limite de tempo", e);
        }
    }

    private void stop(String reason) {
        stopping = true;
        String job = jobId;
        log.info("parando {}: {}", job, reason);
        events.event(clock.tick(), "JOB_STOP", job + " motivo " + reason);

        FinalResult own = node.finishJob(job);
        if (own.hasBest()) {
            best.offer(node.id(), own.getHeader().getLamport(), Node.toTour(own.getBest()));
            maxGeneration = Math.max(maxGeneration, own.getGenerations());
        }
        AtomicInteger pending = new AtomicInteger(peers.ring().size());
        if (pending.get() == 0) {
            complete(job, reason);
        }
        for (int peer : peers.ring()) {
            StopJobMsg msg = StopJobMsg.newBuilder().setHeader(node.header()).setJobId(job).build();
            peers.call(peer, stub -> stub.stopJob(msg), FinalResult::getHeader,
                    reply -> {
                        onFinalResult(job, reply);
                        if (pending.decrementAndGet() == 0) {
                            complete(job, reason);
                        }
                    },
                    failure -> {
                        if (pending.decrementAndGet() == 0) {
                            complete(job, reason);
                        }
                    });
        }
    }

    private synchronized void onFinalResult(String job, FinalResult reply) {
        if (job.equals(jobId) && reply.hasBest()) {
            best.offer(reply.getHeader().getSenderId(), reply.getHeader().getLamport(), Node.toTour(reply.getBest()));
            maxGeneration = Math.max(maxGeneration, reply.getGenerations());
        }
    }

    private synchronized void complete(String job, String reason) {
        if (!job.equals(jobId)) {
            return;
        }
        JobResult r = new JobResult(job, config.instance(), best.best(), best.bestNode(), maxGeneration, reason,
                System.currentTimeMillis() - jobStartMs);
        result = r;
        lastFinishedJob = job;
        jobId = "";
        stopping = false;
        events.event(clock.tick(), "JOB_END", job + " custo " + (r.best() == null ? "-" : r.best().cost())
                + " geracoes " + maxGeneration + " motivo " + reason);
        node.onJobCompleted(r);
    }

    public synchronized String jobId() {
        return jobId;
    }

    /** Custo do melhor global do job corrente, ou -1. */
    public synchronized long bestCost() {
        return best == null || best.best() == null || jobId.isEmpty() ? -1 : best.best().cost();
    }

    public JobResult result() {
        return result;
    }
}
